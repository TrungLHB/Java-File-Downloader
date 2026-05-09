import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.HashSet;
import java.util.Set;

/**
 * Tracks which chunks of a multipart download have been fully written to disk.
 *
 * The progress state is persisted as a plain-text file (one completed chunk
 * index per line) placed next to the destination file with a .progress suffix.
 * This allows resuming an interrupted download by skipping already-completed chunks.
 *
 * Thread safety: markComplete and save are synchronized
 * so that concurrent chunk tasks can safely update shared state.
 */
public class DownloadProgress {

    private final Path progressFile;
    private final Set<Integer> completedChunks;

    public DownloadProgress(String destinationPath) {
        this.progressFile   = Paths.get(destinationPath + ".progress");
        this.completedChunks = new HashSet<>();
    }

    public void load() throws IOException {
        if (!Files.exists(progressFile)) return;
        for (String line : Files.readAllLines(progressFile)) {
            String trimmed = line.trim();
            if (!trimmed.isEmpty()) {
                completedChunks.add(Integer.parseInt(trimmed));
            }
        }
    }

    public boolean isComplete(int chunkIndex) {
        return completedChunks.contains(chunkIndex);
    }

    public synchronized void markComplete(int chunkIndex) {
        completedChunks.add(chunkIndex);
    }

    // Save the current completed-chunk to the progress file.
    public synchronized void save() throws IOException {
        StringBuilder sb = new StringBuilder();
        for (int idx : completedChunks) {
            sb.append(idx).append('\n');
        }
        Files.writeString(progressFile, sb.toString());
    }

    // Deletes the progress file once the download has fully completed.
    public void delete() throws IOException {
        Files.deleteIfExists(progressFile);
    }

    public boolean exists() {
        return Files.exists(progressFile);
    }

    public Path getProgressFile() {
        return progressFile;
    }
}
