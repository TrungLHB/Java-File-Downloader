# Java File Downloader

A high-performance, multi-threaded file downloader in pure Java — no external dependencies.

Downloads files in parallel chunks using HTTP Range requests, writing each chunk directly to its final offset via `RandomAccessFile`. No temp files, no merge step.

## Features

- **Chunked parallel downloads** — splits files into 4 concurrent byte-range requests for maximum throughput.
- **Pause & resume** — completed chunks are checkpointed to a `.progress` file. Interrupted downloads automatically resume from where they left off.
- **SHA-256 integrity verification** — optionally supply an expected hash; the downloader computes and compares it after assembly.
- **Smart retry with exponential back-off** — transient errors (5xx, 429, network failures) are retried up to 3 times. Permanent errors (4xx) fail immediately.
- **Zero-copy assembly** — chunks write directly to the correct file offset. No temporary files, no final merge pass.

## Usage

```bash
java DownloadManager <url> <destination> [expected-sha256]
```

```bash
# Basic download
java DownloadManager https://example.com/large-file.zip ./large-file.zip

# With integrity check
java DownloadManager https://example.com/large-file.zip ./large-file.zip abc123...
```

## Project Structure

```
src/
├── DownloadManager.java      # Orchestrator — splits file, manages thread pool, verifies hash
├── DownloadChunkTask.java    # Callable that downloads one byte range with retry logic
├── DownloadProgress.java     # Tracks & persists completed chunks for resume support
└── DownloadUtils.java        # HTTP helpers (HEAD, Range) and SHA-256 computation

test/
├── DownloadManagerTest.java  # End-to-end: download, integrity check, pause/resume
├── DownloadChunkTaskTest.java# Chunk correctness, offset isolation, concurrency, retry behavior
└── TestHttpdServer.java      # Dockerized Apache httpd wrapper for integration tests
```

## Testing

Tests spin up a real Apache HTTP server via Docker to validate range requests and file integrity — no mocking.

```bash
# Requires Docker to be running
javac -cp junit-platform.jar test/*.java src/*.java
```
