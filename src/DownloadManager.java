import java.io.IOException;
import java.io.RandomAccessFile;
import java.net.URISyntaxException;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.*;

/**
 * High-performance download manager that downloads a single file in multiple
 * concurrent chunks using HTTP Range requests.
 * TODO: Implement a single-threaded fallback
 */
public class DownloadManager {

    private static final int NUM_THREADS = 4;

    /**
     * Downloads a single file from fileUrl into destination
     * using #NUM_THREADS concurrent chunk-download threads.
     *
     * @param fileUrl     The HTTP(S) URL of the file to download.
     * @param destination The absolute local path where the file will be saved.
     * @throws IOException          If the server does not report a valid Content-Length.
     * @throws InterruptedException If the calling thread is interrupted while waiting.
     * @throws URISyntaxException   If fileUrl is not a valid URI.
     */
    public void startDownload(String fileUrl, String destination)
            throws IOException, InterruptedException, URISyntaxException {

        // Determine file size via HEAD request
        long contentLength = DownloadUtils.httpContentLength(fileUrl);
        if (contentLength <= 0) {
            throw new IOException("Server did not return a valid Content-Length for: " + fileUrl);
        }
        System.out.printf("File size: %d bytes — splitting into %d chunks%n",
                contentLength, NUM_THREADS);

        // Pre-allocate the destination file
        try (RandomAccessFile raf = new RandomAccessFile(destination, "rw")) {
            raf.setLength(contentLength);
        }

        // Divide into byte ranges and submit chunk tasks
        long chunkSize = contentLength / NUM_THREADS;
        List<Callable<String>> tasks = new ArrayList<>();

        for (int i = 0; i < NUM_THREADS; i++) {
            long start = i * chunkSize;
            long end = (i == NUM_THREADS - 1) ? contentLength - 1 : start + chunkSize - 1; // The last chunk takes any remainder bytes
            tasks.add(new DownloadChunkTask(fileUrl, destination, start, end));
        }

        // Execute all chunks concurrently
        ExecutorService executor = Executors.newFixedThreadPool(NUM_THREADS);
        try {
            List<Future<String>> results = executor.invokeAll(tasks);
            for (Future<String> result : results) {
                try {
                    System.out.println(result.get());
                } catch (ExecutionException e) {
                    System.err.println("Chunk download failed: " + e.getCause().getMessage());
                    throw new RuntimeException("Chunk download failed", e.getCause());
                }
            }
        } finally {
            executor.shutdown();
        }

        System.out.println("Download complete: " + destination);
    }

    public static void main(String[] args) throws Exception {
        if (args.length < 2) {
            System.err.println("Usage: DownloadManager <url> <destination>");
            System.exit(1);
        }
        new DownloadManager().startDownload(args[0], args[1]);
    }
}