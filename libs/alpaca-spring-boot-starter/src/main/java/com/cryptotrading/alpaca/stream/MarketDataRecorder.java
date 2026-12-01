package com.cryptotrading.alpaca.stream;

import java.io.BufferedWriter;
import java.io.Closeable;
import java.io.IOException;
import java.io.OutputStreamWriter;
import java.io.Writer;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.time.Instant;
import java.util.zip.GZIPOutputStream;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Writes raw market data messages for alpaca-mock's replay: gzip-compressed JSON Lines, one line per
 * received WebSocket message, {@code {"receivedAt":"<RFC 3339>","message":<the message exactly as
 * received>}} (docs/alpaca-mock/replay-format.md). Each line is flushed (gzip sync flush), so a file is
 * readable up to the last line even when the process stops abruptly; {@link #close()} finishes it properly.
 * Write errors stop the recording and are logged once.
 */
public final class MarketDataRecorder implements Closeable {

    private static final Logger log = LoggerFactory.getLogger(MarketDataRecorder.class);

    private final Path file;
    private final Writer out;
    private boolean closed;
    private long lines;

    /** Creates the file (and its directory); fails if it exists. */
    public MarketDataRecorder(Path file) throws IOException {
        this.file = file;
        Path directory = file.toAbsolutePath().getParent();
        if (directory != null) {
            Files.createDirectories(directory);
        }
        this.out = new BufferedWriter(new OutputStreamWriter(
                new GZIPOutputStream(Files.newOutputStream(file, StandardOpenOption.CREATE_NEW), 8192, true),
                StandardCharsets.UTF_8));
    }

    public Path file() {
        return file;
    }

    /** Lines written so far. */
    public synchronized long lines() {
        return lines;
    }

    public synchronized void record(Instant receivedAt, String message) {
        if (closed) {
            return;
        }
        try {
            out.write("{\"receivedAt\":\"" + receivedAt + "\",\"message\":" + message.strip() + "}\n");
            out.flush();
            lines++;
        } catch (IOException e) {
            closed = true;
            log.error("Recording to {} stopped: {}", file, e.toString());
        }
    }

    @Override
    public synchronized void close() {
        if (closed) {
            return;
        }
        closed = true;
        try {
            out.close();
            log.info("Recording {} closed ({} messages)", file, lines);
        } catch (IOException e) {
            log.error("Could not close the recording {}: {}", file, e.toString());
        }
    }
}
