import java.io.IOException;
import java.io.RandomAccessFile;
import java.net.URISyntaxException;
import java.util.concurrent.Callable;

public class DownloadChunkTask implements Callable<String> {

    private final String fileUrl;
    private final String destPath;
    private final long startByte;
    private final long endByte;

    /**
     * @param fileUrl   The full URL of the file to download.
     * @param destPath  The absolute path of the pre-allocated destination file.
     * @param startByte The first byte of the range (inclusive).
     * @param endByte   The last byte of the range (inclusive).
     */
    public DownloadChunkTask(String fileUrl, String destPath, long startByte, long endByte) {
        this.fileUrl = fileUrl;
        this.destPath = destPath;
        this.startByte = startByte;
        this.endByte = endByte;
    }

    @Override
    public String call() throws IOException, URISyntaxException {
        System.out.printf("Chunk [%d-%d] starting%n", startByte, endByte);

        try (RandomAccessFile raf = new RandomAccessFile(destPath, "rw")) {
            DownloadUtils.httpRange(fileUrl, raf, startByte, endByte);
        }

        System.out.printf("Chunk [%d-%d] completed%n", startByte, endByte);
        return String.format("OK: bytes %d-%d from %s", startByte, endByte, fileUrl);
    }
}
