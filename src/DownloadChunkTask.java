import java.io.IOException;
import java.io.RandomAccessFile;
import java.net.URISyntaxException;
import java.util.concurrent.Callable;

/**
 * Downloads one byte-range chunk of a remote file directly
 * into the correct offset of a pre-allocated destination file.
 *
 * On errors (5xx, 429, or network-level I/O failures) the task
 * automatically retries up to #MAX_RETRIES times with exponential back-off
 * Permanent HTTP errors (4xx other than 429) are propagated immediately without retrying.
 *
 * After a successful write the task marks its index as complete in the shared
 * DownloadProgress and persists it to disk, enabling resume after cancellation.
 */
public class DownloadChunkTask implements Callable<String> {

    private static final int  MAX_RETRIES       = 3;
    private static final long INITIAL_BACKOFF_MS = 500;

    private final String fileUrl;
    private final String destPath;
    private final long startByte;
    private final long endByte;
    private final int chunkIndex;
    private final DownloadProgress progress;

    /**
     * @param fileUrl    The full URL of the file to download.
     * @param destPath   The absolute path of the pre-allocated destination file.
     * @param startByte  The first byte of the range (inclusive).
     * @param endByte    The last byte of the range (inclusive).
     * @param chunkIndex Zero-based index of this chunk (used for progress tracking).
     * @param progress   Shared progress tracker; updated and saved after a successful write.
     */
    public DownloadChunkTask(
            String fileUrl, String destPath, long startByte,
            long endByte, int chunkIndex, DownloadProgress progress
    ) {
        this.fileUrl = fileUrl;
        this.destPath = destPath;
        this.startByte = startByte;
        this.endByte = endByte;
        this.chunkIndex = chunkIndex;
        this.progress = progress;
    }

    @Override
    public String call() throws IOException, URISyntaxException, InterruptedException {
        System.out.printf("Chunk %d [%d-%d] starting%n", chunkIndex, startByte, endByte);

        IOException lastException = null;

        for (int attempt = 0; attempt <= MAX_RETRIES; attempt++) {

            // Honor cancellation / interruption between retry attempts
            if (Thread.currentThread().isInterrupted()) {
                throw new InterruptedException("Chunk " + chunkIndex + " interrupted before attempt " + attempt);
            }

            if (attempt > 0) {
                long backoffMs = INITIAL_BACKOFF_MS * (1L << (attempt - 1)); // 500, 1000, 2000 ms
                System.out.printf("Chunk %d [%d-%d] retrying (attempt %d/%d) after %d ms%n",
                        chunkIndex, startByte, endByte, attempt, MAX_RETRIES, backoffMs);
                Thread.sleep(backoffMs); // throws InterruptedException if cancelled
            }

            try {
                try (RandomAccessFile raf = new RandomAccessFile(destPath, "rw")) {
                    DownloadUtils.httpRange(fileUrl, raf, startByte, endByte);
                }

                // Success — persist progress checkpoint
                progress.markComplete(chunkIndex);
                progress.save();

                System.out.printf("Chunk %d [%d-%d] completed%n", chunkIndex, startByte, endByte);
                return String.format("OK: bytes %d-%d from %s", startByte, endByte, fileUrl);

            } catch (IOException e) {
                lastException = e;
                if (!isRetryable(e)) {
                    throw e; // permanent error — fail fast
                }
                System.err.printf("Chunk %d [%d-%d] transient error (attempt %d/%d): %s%n",
                        chunkIndex, startByte, endByte, attempt + 1, MAX_RETRIES + 1, e.getMessage());
            }
        }

        throw new IOException(String.format(
                "Chunk %d [%d-%d] failed after %d attempts",
                chunkIndex, startByte, endByte, MAX_RETRIES + 1),
                lastException);
    }

    private static boolean isRetryable(IOException e) {
        String msg = e.getMessage();
        if (msg != null && msg.startsWith("Expected HTTP 206 Partial Content but got ")) {
            try {
                // Message format: "Expected HTTP 206 Partial Content but got NNN for range …"
                String afterGot = msg.substring("Expected HTTP 206 Partial Content but got ".length());
                int code = Integer.parseInt(afterGot.split(" ")[0]);
                return DownloadUtils.isRetryableStatusCode(code);
            } catch (NumberFormatException ignored) {
                return false;
            }
        }
        // Network-level errors (connection reset, socket timeout, etc.) are retryable
        return true;
    }
}
