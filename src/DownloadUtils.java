import java.io.IOException;
import java.io.InputStream;
import java.io.RandomAccessFile;
import java.net.HttpURLConnection;
import java.net.URI;
import java.net.URISyntaxException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;

public class DownloadUtils {

    private static final int BUFFER_SIZE = 8192;

    private DownloadUtils() {}

    /**
     * Sends an HTTP HEAD request and returns the Content-Length of the resource,
     * or -1 if the server does not report one.
     */
    public static long httpContentLength(String fileUrl) throws IOException, URISyntaxException {
        HttpURLConnection conn = (HttpURLConnection) new URI(fileUrl).toURL().openConnection();
        conn.setRequestMethod("HEAD");
        try {
            conn.connect();
            return conn.getContentLengthLong();
        } finally {
            conn.disconnect();
        }
    }

    /**
     * Downloads a specific byte range of a remote file directly into a
     * pre-allocated RandomAccessFile at the given offset.
     * Uses the HTTP Range: bytes=start-end header. The server must
     * respond with HTTP 206 Partial Content; an IOException is thrown otherwise.
     */
    public static void httpRange(String fileUrl, RandomAccessFile raf, long startByte, long endByte)
            throws IOException, URISyntaxException {

        String rangeHeader = "bytes=" + startByte + "-" + endByte;
        HttpURLConnection conn = (HttpURLConnection) new URI(fileUrl).toURL().openConnection();
        conn.setRequestProperty("Range", rangeHeader);
        conn.connect();

        try {
            int responseCode = conn.getResponseCode();
            if (responseCode != HttpURLConnection.HTTP_PARTIAL) {
                throw new IOException(
                    "Expected HTTP 206 Partial Content but got " + responseCode +
                    " for range " + rangeHeader
                );
            }

            raf.seek(startByte);
            try (InputStream in = conn.getInputStream()) {
                byte[] buffer = new byte[BUFFER_SIZE];
                int bytesRead;
                while ((bytesRead = in.read(buffer)) != -1) {
                    raf.write(buffer, 0, bytesRead);
                }
            }
        } finally {
            conn.disconnect();
        }
    }

    /**
     * Computes the SHA-256 digest of a local file and returns it as a lowercase hex string.
     */
    public static String computeSHA256(Path file) throws IOException {
        try {
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            try (InputStream in = Files.newInputStream(file)) {
                byte[] buffer = new byte[BUFFER_SIZE];
                int bytesRead;
                while ((bytesRead = in.read(buffer)) != -1) {
                    digest.update(buffer, 0, bytesRead);
                }
            }
            byte[] hash = digest.digest();
            StringBuilder hex = new StringBuilder(hash.length * 2);
            for (byte b : hash) {
                hex.append(String.format("%02x", b));
            }
            return hex.toString();
        } catch (NoSuchAlgorithmException e) {
            throw new RuntimeException("SHA-256 not available on this JVM", e);
        }
    }

    /**
     * Check if HTTP status codes represent transient server-side
     * or rate-limiting conditions that are safe to retry.
     */
    public static boolean isRetryableStatusCode(int code) {
        return code == 429 || code == 500 || code == 502 || code == 503 || code == 504;
    }
}
