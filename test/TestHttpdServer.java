import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.PosixFilePermissions;

import static org.junit.jupiter.api.Assertions.assertEquals;

/**
 * Manages the lifecycle of a Docker-hosted Apache httpd server for integration tests.
 * 
 * Example usage:
 * 
 * private static final TestHttpdServer SERVER = new TestHttpdServer("my_container", 8080, "file.bin", content);
 * 
 * @BeforeAll
 * static void setUp() throws Exception {
 *     SERVER.start();
 * }
 * 
 * @AfterAll
 * static void tearDown() throws Exception {
 *     SERVER.stop();
 * }
 */
class TestHttpdServer {

    private static final int STARTUP_WAIT_MS = 3000;

    private final String containerName;
    private final int port;
    private final String fileName;
    private final byte[] fileContent;

    /** Temporary directory where downloaded files can be written during tests. */
    final Path downloadDir;

    TestHttpdServer(String containerName, int port, String fileName, byte[] fileContent)
            throws Exception {
        this.containerName = containerName;
        this.port          = port;
        this.fileName      = fileName;
        this.fileContent   = fileContent;
        this.downloadDir   = Files.createTempDirectory("downloads_" + containerName);
    }

    String urlFor(String filename) {
        return "http://localhost:" + port + "/" + filename;
    }

    void start() throws Exception {
        // Create htdocs with world-readable/executable permissions so Apache can serve from it
        Path htdocsDir = Files.createTempDirectory("htdocs_" + containerName);
        Files.setPosixFilePermissions(htdocsDir, PosixFilePermissions.fromString("rwxr-xr-x"));

        // Write the test file with world-readable permissions
        Path servedFile = htdocsDir.resolve(fileName);
        Files.write(servedFile, fileContent);
        Files.setPosixFilePermissions(servedFile, PosixFilePermissions.fromString("rw-r--r--"));

        // Start the httpd container in the background
        ProcessBuilder pb = new ProcessBuilder(
                "docker", "run", "--rm", "-d",
                "--name", containerName,
                "-p", port + ":80",
                "-v", htdocsDir.toAbsolutePath() + ":/usr/local/apache2/htdocs/",
                "httpd:latest"
        );
        pb.inheritIO();
        assertEquals(0, pb.start().waitFor(), "Failed to start Docker container: " + containerName);

        Thread.sleep(STARTUP_WAIT_MS);
    }

    void stop() throws Exception {
        new ProcessBuilder("docker", "stop", containerName).inheritIO().start().waitFor();
    }
}
