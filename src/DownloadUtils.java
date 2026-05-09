import java.io.IOException;
import java.io.InputStream;
import java.io.RandomAccessFile;
import java.net.HttpURLConnection;
import java.net.URI;
import java.net.URISyntaxException;

public class DownloadUtils {

    private static final int BUFFER_SIZE = 8192;

    private DownloadUtils() {}

    /**
     * Sends an HTTP HEAD request and returns the Content-Length of the resource, or -1 if the server does not report one.
     *
     * @param fileUrl The URL of the resource.
     * @return The content length in bytes, or -1.
     * @throws IOException On network or I/O error.
     * @throws URISyntaxException If fileUrl is not a valid URI.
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
     *
     * @param fileUrl The URL of the file.
     * @param raf An open RandomAccessFile to write into.
     * @param startByte The first byte of the range (inclusive).
     * @param endByte The last byte of the range (inclusive).
     * @throws IOException If the server does not return HTTP 206, or on I/O error.
     * @throws URISyntaxException If fileUrl is not a valid URI.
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
     * Performs a plain HTTP GET request and writes the full response body into
     * a pre-allocated RandomAccessFile starting at offset 0.
     *
     * @param fileUrl The URL of the file.
     * @param raf An open RandomAccessFile to write into.
     * @throws IOException On network or I/O error.
     * @throws URISyntaxException If fileUrl is not a valid URI.
     */
    public static void httpGet(String fileUrl, RandomAccessFile raf)
            throws IOException, URISyntaxException {

        HttpURLConnection conn = (HttpURLConnection) new URI(fileUrl).toURL().openConnection();
        conn.connect();

        try {
            int responseCode = conn.getResponseCode();
            if (responseCode != HttpURLConnection.HTTP_OK) {
                throw new IOException(
                    "Expected HTTP 200 OK but got " + responseCode + " for: " + fileUrl
                );
            }

            raf.seek(0);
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
}
