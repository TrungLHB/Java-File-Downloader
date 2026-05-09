import java.io.IOException;
import java.io.RandomAccessFile;
import java.net.URISyntaxException;
import java.nio.file.Paths;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * High-performance download manager that downloads a single file in multiple
 * concurrent chunks using HTTP Range requests.
 *
 * After all chunks are assembled, the manager computes a SHA-256 digest of the
 * downloaded file.
 *
 * Each completed chunk is immediately checkpointed to a <destination>.progress file.
 * If the download is canceled or the JVM exits,
 * a subsequent call to startDownload with the same destination will
 * automatically skip already-completed chunks and resume from where it left off.
 * The progress file is deleted once all chunks are successfully downloaded.
 *
 * Transient errors are retried up to 3 times with exponential back-off;
 * permanent HTTP errors fail immediately.
 */
public class DownloadManager {

    private static final int NUM_THREADS = 4;
    private final AtomicBoolean cancelled = new AtomicBoolean(false);
    private volatile ExecutorService executor;

    /**
     * @param fileUrl        The HTTP(S) URL of the file to download.
     * @param destination    The absolute local path where the file will be saved.
     * @param expectedSha256 Optional lowercase hex SHA-256 digest to verify after
     *                       download. Pass null to skip comparison (the
     *                       computed digest is still logged).
     *
     * @throws IOException          If the server does not report a valid Content-Length,
     *                              if any chunk permanently fails, or if the integrity
     *                              check fails.
     * @throws InterruptedException If the calling thread is interrupted while waiting.
     * @throws URISyntaxException   If null is not a valid URI.
     */
    public void startDownload(String fileUrl, String destination, String expectedSha256)
            throws IOException, InterruptedException, URISyntaxException {

        cancelled.set(false);

        // Load any existing progress from a previous (interrupted) run
        DownloadProgress progress = new DownloadProgress(destination);
        progress.load();

        // Determine file size via HEAD request
        long contentLength = DownloadUtils.httpContentLength(fileUrl);
        if (contentLength <= 0) {
            throw new IOException("Server did not return a valid Content-Length for: " + fileUrl);
        }
        System.out.printf("File size: %d bytes — splitting into %d chunks%n",
                contentLength, NUM_THREADS);

        // Pre-allocate the destination file (idempotent if already the correct size)
        try (RandomAccessFile raf = new RandomAccessFile(destination, "rw")) {
            raf.setLength(contentLength);
        }

        // Build task list, skipping already-completed chunks
        long chunkSize = contentLength / NUM_THREADS;
        List<Callable<String>> tasks = new ArrayList<>();

        for (int i = 0; i < NUM_THREADS; i++) {
            if (progress.isComplete(i)) {
                System.out.printf("Chunk %d already complete — skipping%n", i);
                continue;
            }
            long start = i * chunkSize;
            long end   = (i == NUM_THREADS - 1) ? contentLength - 1 : start + chunkSize - 1;
            tasks.add(new DownloadChunkTask(fileUrl, destination, start, end, i, progress));
        }

        // Execute remaining chunks concurrently
        if (!tasks.isEmpty()) {
            executor = Executors.newFixedThreadPool(Math.min(NUM_THREADS, tasks.size()));
            try {
                List<Future<String>> results = executor.invokeAll(tasks);
                for (Future<String> result : results) {
                    try {
                        System.out.println(result.get());
                    } catch (CancellationException e) {
                        // Task was cancelled via shutdownNow(); progress already saved by the task
                        System.out.println("A chunk was cancelled.");
                    } catch (ExecutionException e) {
                        Throwable cause = e.getCause();
                        if (cause instanceof InterruptedException) {
                            System.out.println("A chunk was interrupted (download cancelled).");
                        } else {
                            System.err.println("Chunk download failed: " + cause.getMessage());
                            throw new RuntimeException("Chunk download failed", cause);
                        }
                    }
                }
            } finally {
                executor.shutdown();
                executor = null;
            }
        } else {
            System.out.println("All chunks already downloaded — assembling file.");
        }

        // If canceled, stop here — progress file remains for the next resume
        if (cancelled.get()) {
            System.out.println("Download cancelled. Resume by calling startDownload again with the same destination.");
            return;
        }

        // --- Integrity check ---
        String actualSha256 = DownloadUtils.computeSHA256(Paths.get(destination));
        System.out.println("SHA-256: " + actualSha256);

        if (expectedSha256 != null) {
            if (!expectedSha256.equalsIgnoreCase(actualSha256)) {
                throw new IOException(String.format(
                        "Integrity check failed: expected %s but computed %s",
                        expectedSha256, actualSha256));
            }
            System.out.println("Integrity check passed ✓");
        }

        // Clean up progress file — download fully complete
        progress.delete();
        System.out.println("Download complete: " + destination);
    }

    /**
     * Signals the manager to stop downloading as soon as possible.
     * Already-completed chunks are checkpointed; the download can be resumed
     * by calling startDownload again with the same destination.
     */
    public void cancel() {
        cancelled.set(true);
        ExecutorService ex = this.executor;
        if (ex != null) {
            ex.shutdownNow();
        }
    }

    public static void main(String[] args) throws Exception {
        if (args.length < 2) {
            System.err.println("Usage: DownloadManager <url> <destination> [expected-sha256]");
            System.exit(1);
        }
        String expectedSha256 = args.length >= 3 ? args[2] : null;
        new DownloadManager().startDownload(args[0], args[1], expectedSha256);
    }
}