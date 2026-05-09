import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.io.OutputStream;
import java.io.RandomAccessFile;
import java.net.InetSocketAddress;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.List;
import java.util.Random;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.*;

class DownloadChunkTaskTest {

    private static final int FILE_SIZE = 120 * 1024; // 120 KB — divisible into clean thirds
    private static final byte[] ORIGINAL_CONTENT = new byte[FILE_SIZE];
    private static final TestHttpdServer SERVER;

    static {
        new Random(99).nextBytes(ORIGINAL_CONTENT);
        try {
            SERVER = new TestHttpdServer("test_chunk_httpd_server", 8081, "chunk_test.bin", ORIGINAL_CONTENT);
        } catch (Exception e) {
            throw new RuntimeException(e);
        }
    }

    @BeforeAll
    static void setUpServer() throws Exception {
        SERVER.start();
    }

    @AfterAll
    static void tearDownServer() throws Exception {
        SERVER.stop();
    }

    @Test
    void testDownloadsCorrectByteRange() throws Exception {
        long start = 0;
        long end = (FILE_SIZE / 3) - 1;

        Path dest = SERVER.downloadDir.resolve("range_bytes.bin");
        try (RandomAccessFile raf = new RandomAccessFile(dest.toFile(), "rw")) {
            raf.setLength(FILE_SIZE);
        }

        DownloadProgress progress = new DownloadProgress(dest.toString());
        String result = new DownloadChunkTask(SERVER.urlFor("chunk_test.bin"), dest.toString(), start, end, 0, progress).call();
        assertTrue(result.startsWith("OK:"), "Task should return OK status: " + result);

        byte[] downloaded = Files.readAllBytes(dest);
        byte[] expectedChunk = Arrays.copyOfRange(ORIGINAL_CONTENT, (int) start, (int) end + 1);
        byte[] actualChunk = Arrays.copyOfRange(downloaded, (int) start, (int) end + 1);

        assertArrayEquals(expectedChunk, actualChunk,
                "Downloaded bytes should match the original file for the requested range.");
    }

    /**
     * Downloads a middle chunk and verifies that:
     * - The middle section matches the original.
     * - The leading and trailing bytes remain zero (untouched).
     */
    @Test
    void testWritesAtCorrectOffsetLeavingOtherBytesUntouched() throws Exception {
        int third = FILE_SIZE / 3;
        long start = third;
        long end = (2 * third) - 1;

        Path dest = SERVER.downloadDir.resolve("offset_write.bin");

        // Pre-allocate with all zeros — only the [start..end] region should be written
        try (RandomAccessFile raf = new RandomAccessFile(dest.toFile(), "rw")) {
            raf.setLength(FILE_SIZE);
        }

        DownloadProgress progress = new DownloadProgress(dest.toString());
        new DownloadChunkTask(SERVER.urlFor("chunk_test.bin"), dest.toString(), start, end, 1, progress).call();

        byte[] downloaded = Files.readAllBytes(dest);

        // Leading region [0..start-1] must be all zeros
        assertArrayEquals(new byte[(int) start],
                Arrays.copyOfRange(downloaded, 0, (int) start),
                "Bytes before the chunk start should remain zero (untouched).");

        // Middle region [start..end] must match the original file
        assertArrayEquals(Arrays.copyOfRange(ORIGINAL_CONTENT, (int) start, (int) end + 1),
                Arrays.copyOfRange(downloaded, (int) start, (int) end + 1),
                "Bytes within the requested range should match the original file.");

        // Trailing region [end+1..FILE_SIZE-1] must be all zeros
        assertArrayEquals(new byte[FILE_SIZE - (int) end - 1],
                Arrays.copyOfRange(downloaded, (int) end + 1, FILE_SIZE),
                "Bytes after the chunk end should remain zero (untouched).");
    }

    /**
     * Runs two chunk tasks concurrently writing to the same destination file and
     * verifies both halves are written correctly without corrupting each other.
     */
    @Test
    void testConcurrentChunksDoNotCorruptEachOther() throws Exception {
        long mid  = FILE_SIZE / 2;
        String url = SERVER.urlFor("chunk_test.bin");

        Path dest = SERVER.downloadDir.resolve("concurrent_chunks.bin");
        try (RandomAccessFile raf = new RandomAccessFile(dest.toFile(), "rw")) {
            raf.setLength(FILE_SIZE);
        }

        DownloadProgress progress = new DownloadProgress(dest.toString());
        DownloadChunkTask firstHalf  = new DownloadChunkTask(url, dest.toString(), 0,   mid - 1,     0, progress);
        DownloadChunkTask secondHalf = new DownloadChunkTask(url, dest.toString(), mid, FILE_SIZE - 1, 1, progress);

        // Submit both Callables to an executor — invokeAll() handles checked exceptions natively
        ExecutorService executor = Executors.newFixedThreadPool(2);
        try {
            List<Future<String>> futures = executor.invokeAll(List.of(firstHalf, secondHalf));
            for (Future<String> f : futures) {
                f.get(); // rethrows any chunk failure as ExecutionException
            }
        } finally {
            executor.shutdown();
        }

        assertArrayEquals(ORIGINAL_CONTENT, Files.readAllBytes(dest),
                "File assembled from two concurrent chunks should match the original.");
    }

    // =========================================================================
    // Retry tests — use an in-process JDK HttpServer (no Docker required)
    // =========================================================================

    private static final byte[] RETRY_CONTENT = "Hello from the flaky server!".getBytes();

    /**
     * Server returns 503 on the first two requests, then 206 on the third.
     * The task must eventually succeed and write the correct bytes.
     */
    @Test
    void testRetryOnTransient5xxError() throws Exception {
        AtomicInteger requestCount = new AtomicInteger(0);
        final int FAIL_COUNT = 2;

        HttpServer server = HttpServer.create(new InetSocketAddress(0), 0);
        server.setExecutor(Executors.newSingleThreadExecutor());
        server.createContext("/flaky.bin", exchange -> {
            int attempt = requestCount.incrementAndGet();
            if (attempt <= FAIL_COUNT) {
                byte[] body = "Service Unavailable".getBytes();
                exchange.sendResponseHeaders(503, body.length);
                try (OutputStream os = exchange.getResponseBody()) { os.write(body); }
                return;
            }
            String rangeHeader = exchange.getRequestHeaders().getFirst("Range");
            long start = 0, end = RETRY_CONTENT.length - 1;
            if (rangeHeader != null && rangeHeader.startsWith("bytes=")) {
                String[] parts = rangeHeader.substring(6).split("-");
                start = Long.parseLong(parts[0]);
                end   = Long.parseLong(parts[1]);
            }
            int len = (int) (end - start + 1);
            exchange.getResponseHeaders().add("Content-Range",
                    "bytes " + start + "-" + end + "/" + RETRY_CONTENT.length);
            exchange.sendResponseHeaders(206, len);
            try (OutputStream os = exchange.getResponseBody()) {
                os.write(RETRY_CONTENT, (int) start, len);
            }
        });
        server.start();
        int port = server.getAddress().getPort();

        try {
            Path dest = Files.createTempFile("retry_ok_", ".bin");
            try (RandomAccessFile raf = new RandomAccessFile(dest.toFile(), "rw")) {
                raf.setLength(RETRY_CONTENT.length);
            }
            DownloadProgress progress = new DownloadProgress(dest.toString());
            String result = new DownloadChunkTask(
                    "http://localhost:" + port + "/flaky.bin",
                    dest.toString(), 0, RETRY_CONTENT.length - 1, 0, progress).call();

            assertTrue(result.startsWith("OK:"), "Task should succeed after retries: " + result);
            assertArrayEquals(RETRY_CONTENT, Files.readAllBytes(dest),
                    "File content should match after successful retry.");
            assertEquals(FAIL_COUNT + 1, requestCount.get(),
                    "Should have made exactly " + (FAIL_COUNT + 1) + " HTTP requests.");
        } finally {
            server.stop(0);
        }
    }

    /**
     * Server always returns 403. The task must fail immediately after the first
     * request — permanent errors must not be retried.
     */
    @Test
    void testPermanentErrorIsNotRetried() throws Exception {
        AtomicInteger requestCount = new AtomicInteger(0);

        HttpServer server = HttpServer.create(new InetSocketAddress(0), 0);
        server.setExecutor(Executors.newSingleThreadExecutor());
        server.createContext("/forbidden.bin", exchange -> {
            requestCount.incrementAndGet();
            byte[] body = "Forbidden".getBytes();
            exchange.sendResponseHeaders(403, body.length);
            try (OutputStream os = exchange.getResponseBody()) { os.write(body); }
        });
        server.start();
        int port = server.getAddress().getPort();

        try {
            Path dest = Files.createTempFile("retry_fail_", ".bin");
            try (RandomAccessFile raf = new RandomAccessFile(dest.toFile(), "rw")) {
                raf.setLength(100);
            }
            DownloadProgress progress = new DownloadProgress(dest.toString());
            DownloadChunkTask task = new DownloadChunkTask(
                    "http://localhost:" + port + "/forbidden.bin",
                    dest.toString(), 0, 99, 0, progress);

            assertThrows(IOException.class, task::call,
                    "Task should throw immediately on permanent 403.");
            assertEquals(1, requestCount.get(),
                    "Should only make 1 request — no retries for 403.");
        } finally {
            server.stop(0);
        }
    }
}
