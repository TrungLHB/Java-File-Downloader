import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.security.MessageDigest;
import java.util.Random;

import static org.junit.jupiter.api.Assertions.*;

public class DownloadManagerTest {

    private static final int FILE_SIZE = 100 * 1024; // 100 KB
    private static final byte[] ORIGINAL_CONTENT = new byte[FILE_SIZE];
    private static final TestHttpdServer SERVER;

    static {
        new Random(42).nextBytes(ORIGINAL_CONTENT);
        try {
            SERVER = new TestHttpdServer("test_httpd_server", 8080, "testfile.bin", ORIGINAL_CONTENT);
        } catch (Exception e) {
            throw new RuntimeException(e);
        }
    }

    @BeforeAll
    public static void setUpServer() throws Exception {
        SERVER.start();
    }

    @AfterAll
    public static void tearDownServer() throws Exception {
        SERVER.stop();
    }

    @Test
    public void testDownloadManager() throws Exception {
        String fileUrl  = SERVER.urlFor("testfile.bin");
        String destFile = SERVER.downloadDir.resolve("downloaded_testfile.bin").toString();

        new DownloadManager().startDownload(fileUrl, destFile);

        // Verify the file was created
        Path downloadedPath = Paths.get(destFile);
        assertTrue(Files.exists(downloadedPath), "The downloaded file should exist.");

        // Verify file size
        byte[] downloadedContent = Files.readAllBytes(downloadedPath);
        assertEquals(FILE_SIZE, downloadedContent.length,
                "Downloaded file size should match the original.");

        // Verify file integrity via SHA-256 digest
        MessageDigest digest = MessageDigest.getInstance("SHA-256");
        byte[] originalHash = digest.digest(ORIGINAL_CONTENT);
        byte[] downloadedHash = digest.digest(downloadedContent);
        assertArrayEquals(originalHash, downloadedHash,
                "Downloaded file SHA-256 should match the original file.");
    }
}
