import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import java.io.RandomAccessFile;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.List;
import java.util.Random;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;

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

        String result = new DownloadChunkTask(SERVER.urlFor("chunk_test.bin"), dest.toString(), start, end).call();
        assertTrue(result.startsWith("OK:"), "Task should return OK status: " + result);

        byte[] downloaded = Files.readAllBytes(dest);
        byte[] expectedChunk = Arrays.copyOfRange(ORIGINAL_CONTENT, (int) start, (int) end + 1);
        byte[] actualChunk = Arrays.copyOfRange(downloaded, (int) start, (int) end + 1);

        assertArrayEquals(expectedChunk, actualChunk,
                "Downloaded bytes should match the original file for the requested range.");
    }

    /**
     * Downloads a middle chunk and verifies that:
     *   The middle section matches the original.
     *   The leading and trailing bytes remain zero (untouched).
     * This directly validates the offset-write contract of {@link DownloadChunkTask}.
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

        new DownloadChunkTask(SERVER.urlFor("chunk_test.bin"), dest.toString(), start, end).call();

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

        DownloadChunkTask firstHalf  = new DownloadChunkTask(url, dest.toString(), 0,   mid - 1);
        DownloadChunkTask secondHalf = new DownloadChunkTask(url, dest.toString(), mid, FILE_SIZE - 1);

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
}
