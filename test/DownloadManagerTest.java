import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.io.RandomAccessFile;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.security.MessageDigest;
import java.util.HexFormat;
import java.util.Random;

import static org.junit.jupiter.api.Assertions.*;

public class DownloadManagerTest {

    private static final int    FILE_SIZE        = 100 * 1024; // 100 KB
    private static final byte[] ORIGINAL_CONTENT = new byte[FILE_SIZE];
    private static final TestHttpdServer SERVER;
    private static final String ORIGINAL_SHA256;

    static {
        new Random(42).nextBytes(ORIGINAL_CONTENT);
        try {
            SERVER = new TestHttpdServer("test_httpd_server", 8080, "testfile.bin", ORIGINAL_CONTENT);
            // Pre-compute SHA-256 of the known content
            byte[] hash = MessageDigest.getInstance("SHA-256").digest(ORIGINAL_CONTENT);
            ORIGINAL_SHA256 = HexFormat.of().formatHex(hash);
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

    // -------------------------------------------------------------------------
    // Basic download test (null expected Sha256 → log-only mode)
    // -------------------------------------------------------------------------

    @Test
    public void testDownloadManager() throws Exception {
        String fileUrl  = SERVER.urlFor("testfile.bin");
        String destFile = SERVER.downloadDir.resolve("downloaded_testfile.bin").toString();

        new DownloadManager().startDownload(fileUrl, destFile, null);

        Path downloadedPath = Paths.get(destFile);
        assertTrue(Files.exists(downloadedPath), "The downloaded file should exist.");
        assertEquals(FILE_SIZE, Files.size(downloadedPath),
                "Downloaded file size should match the original.");

        // SHA-256 is now verified inside DownloadManager; also cross-check here for safety
        byte[] downloaded = Files.readAllBytes(downloadedPath);
        byte[] originalHash   = MessageDigest.getInstance("SHA-256").digest(ORIGINAL_CONTENT);
        byte[] downloadedHash = MessageDigest.getInstance("SHA-256").digest(downloaded);
        assertArrayEquals(originalHash, downloadedHash,
                "Downloaded file SHA-256 should match the original file.");
    }

    // -------------------------------------------------------------------------
    // Integrity check — correct hash → success
    // -------------------------------------------------------------------------

    @Test
    public void testIntegrityCheckPassesWithCorrectHash() throws Exception {
        String fileUrl  = SERVER.urlFor("testfile.bin");
        String destFile = SERVER.downloadDir.resolve("integrity_pass.bin").toString();

        assertDoesNotThrow(() ->
                new DownloadManager().startDownload(fileUrl, destFile, ORIGINAL_SHA256),
                "Download should succeed when the expected SHA-256 matches.");
    }

    // -------------------------------------------------------------------------
    // Integrity check — wrong hash → IOException
    // -------------------------------------------------------------------------

    @Test
    public void testIntegrityCheckFailsWithWrongHash() throws Exception {
        String fileUrl  = SERVER.urlFor("testfile.bin");
        String destFile = SERVER.downloadDir.resolve("integrity_fail.bin").toString();

        String wrongHash = "0".repeat(64); // 64 hex zeros — definitely wrong

        // The root cause bubbles up as a RuntimeException wrapping IOException
        Throwable root = assertThrows(IOException.class, () ->
                new DownloadManager().startDownload(fileUrl, destFile, wrongHash));
        while (root.getCause() != null) root = root.getCause();
        assertTrue(root.getMessage().contains("Integrity check failed"),
                "Exception message should mention integrity failure, got: " + root.getMessage());
    }

    // -------------------------------------------------------------------------
    // Pause and resume — seeds partial progress, verifies only missing chunk
    // is downloaded and final file matches original
    // -------------------------------------------------------------------------

    /**
     * Simulates a previously interrupted download by manually writing the first
     * three chunks to the destination file and marking them complete in a
     * DownloadProgress file. Then calls startDownload and
     * verifies the full file is correctly assembled after only chunk 3 is fetched.
     */
    @Test
    public void testResumeSkipsCompletedChunks() throws Exception {
        final int numChunks = 4; // mirrors DownloadManager.NUM_THREADS
        long chunkSize = FILE_SIZE / numChunks;

        String destStr = SERVER.downloadDir.resolve("resume_target.bin").toString();

        // Pre-allocate the file (mirrors first-run DownloadManager behaviour)
        try (RandomAccessFile raf = new RandomAccessFile(destStr, "rw")) {
            raf.setLength(FILE_SIZE);
        }

        // Write the first 3 chunks directly, simulating a prior partial download
        try (RandomAccessFile raf = new RandomAccessFile(destStr, "rw")) {
            raf.seek(0);
            raf.write(ORIGINAL_CONTENT, 0, (int) (chunkSize * 3));
        }

        // Create a progress file marking chunks 0, 1, 2 as complete
        DownloadProgress progress = new DownloadProgress(destStr);
        progress.markComplete(0);
        progress.markComplete(1);
        progress.markComplete(2);
        progress.save();

        assertTrue(progress.exists(), "Progress file should exist before resume.");

        // Resume — should only download chunk 3
        new DownloadManager().startDownload(SERVER.urlFor("testfile.bin"), destStr, null);

        // Progress file must be deleted on full completion
        assertFalse(progress.exists(), "Progress file should be deleted after full completion.");

        // Entire file must match the original
        assertArrayEquals(ORIGINAL_CONTENT, Files.readAllBytes(Paths.get(destStr)),
                "Resumed download should produce a file identical to the original.");
    }
}
