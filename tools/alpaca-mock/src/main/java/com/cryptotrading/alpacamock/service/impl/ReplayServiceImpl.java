package com.cryptotrading.alpacamock.service.impl;

import com.cryptotrading.alpacamock.config.MockJson;
import com.cryptotrading.alpacamock.config.MockProperties;
import com.cryptotrading.alpacamock.model.dto.ReplayStatus;
import com.cryptotrading.alpacamock.service.ExchangeService;
import com.cryptotrading.alpacamock.service.MarketDataStreamService;
import com.cryptotrading.alpacamock.service.ReplayService;
import jakarta.annotation.PreDestroy;
import java.io.BufferedReader;
import java.io.EOFException;
import java.io.IOException;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.locks.LockSupport;
import java.util.zip.GZIPInputStream;
import org.jspecify.annotations.Nullable;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.context.event.EventListener;
import org.springframework.core.io.Resource;
import org.springframework.core.io.ResourceLoader;
import org.springframework.stereotype.Service;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.node.ObjectNode;

/**
 * Replays a recording (docs/alpaca-mock/replay-format.md) on its own thread: the gaps between the
 * {@code receivedAt} of the lines are kept, divided by the speed. Only data messages ({@code T} = t, q, o, b)
 * are used; they go to the exchange first (order books, matching) and then to the stream subscribers.
 */
@Service
public class ReplayServiceImpl implements ReplayService {

    private static final Logger log = LoggerFactory.getLogger(ReplayServiceImpl.class);

    private static final Set<String> DATA_TYPES = Set.of("t", "q", "o", "b");

    private final MockProperties.Replay settings;
    private final ResourceLoader resourceLoader;
    private final ExchangeService exchange;
    private final MarketDataStreamService stream;

    private volatile @Nullable Thread worker;
    private final AtomicLong linesReplayed = new AtomicLong();
    private final AtomicInteger loopsCompleted = new AtomicInteger();
    private volatile @Nullable String lastError;

    public ReplayServiceImpl(
            MockProperties properties,
            ResourceLoader resourceLoader,
            ExchangeService exchange,
            MarketDataStreamService stream) {
        this.settings = properties.getReplay();
        this.resourceLoader = resourceLoader;
        this.exchange = exchange;
        this.stream = stream;
    }

    @EventListener(ApplicationReadyEvent.class)
    public void startOnReady() {
        if (!settings.isEnabled()) {
            log.info("Market data replay is off (mock.replay.enabled=false)");
            return;
        }
        start();
    }

    @Override
    public synchronized void restart() {
        if (!settings.isEnabled()) {
            return;
        }
        stop();
        start();
    }

    @Override
    public ReplayStatus status() {
        Thread current = worker;
        return new ReplayStatus(
                settings.isEnabled(),
                current != null && current.isAlive(),
                settings.getFile(),
                settings.getSpeed(),
                linesReplayed.get(),
                loopsCompleted.get(),
                lastError);
    }

    @PreDestroy
    public synchronized void stop() {
        Thread current = worker;
        worker = null;
        if (current != null) {
            current.interrupt();
            try {
                current.join(Duration.ofSeconds(5));
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
        }
    }

    private synchronized void start() {
        if (!(settings.getSpeed() > 0)) {
            lastError = "mock.replay.speed must be > 0";
            log.warn("Market data replay not started: {}", lastError);
            return;
        }
        Resource resource = resourceLoader.getResource(settings.getFile());
        if (!resource.exists()) {
            lastError = "file not found: " + settings.getFile();
            log.warn(
                    "Market data replay not started, {} (record one with alpaca-probe, see"
                            + " docs/alpaca-mock/replay-format.md); order books only come from POST /admin/orderbooks",
                    settings.getFile());
            return;
        }
        linesReplayed.set(0);
        loopsCompleted.set(0);
        lastError = null;
        Thread thread = new Thread(() -> run(resource), "replay");
        thread.setDaemon(true);
        worker = thread;
        thread.start();
        log.info("Replaying {} at {}x (loop {})", settings.getFile(), settings.getSpeed(), settings.isLoop());
    }

    private void run(Resource resource) {
        Thread self = Thread.currentThread();
        try {
            do {
                int lines = replayOnce(resource, self);
                if (worker != self) {
                    return;
                }
                if (lines == 0) {
                    lastError = "no replayable lines in " + settings.getFile();
                    log.warn("Market data replay stopped: {}", lastError);
                    return;
                }
                loopsCompleted.incrementAndGet();
            } while (settings.isLoop());
            log.info("Market data replay finished after {} line(s)", linesReplayed.get());
        } catch (IOException | RuntimeException e) {
            lastError = e.toString();
            log.error("Market data replay failed", e);
        }
    }

    /** Replays the file once; returns the number of lines with data, or stops early when interrupted. */
    private int replayOnce(Resource resource, Thread self) throws IOException {
        int lines = 0;
        try (BufferedReader reader = new BufferedReader(
                new InputStreamReader(new GZIPInputStream(resource.getInputStream()), StandardCharsets.UTF_8))) {
            Instant first = null;
            long startNanos = 0;
            Duration shift = Duration.ZERO;
            String line;
            while ((line = readLine(reader)) != null) {
                if (worker != self || self.isInterrupted()) {
                    return lines;
                }
                if (line.isBlank()) {
                    continue;
                }
                JsonNode entry;
                Instant receivedAt;
                try {
                    entry = MockJson.MAPPER.readTree(line);
                    receivedAt = Instant.parse(entry.path("receivedAt").asString(""));
                } catch (JacksonException | java.time.format.DateTimeParseException e) {
                    log.warn("Skipping invalid replay line: {}", e.toString());
                    continue;
                }
                if (first == null) {
                    first = receivedAt;
                    startNanos = System.nanoTime();
                    shift = Duration.ZERO;
                    if (settings.isShiftTimestamps()) {
                        Shift s = Shift.of(Duration.between(first, Instant.now()), settings.isAlignStart());
                        shift = s.shift();
                        startNanos += s.delay().toNanos();
                    }
                }
                long due =
                        startNanos + (long) (Duration.between(first, receivedAt).toNanos() / settings.getSpeed());
                long wait;
                while ((wait = due - System.nanoTime()) > 0) {
                    LockSupport.parkNanos(wait);
                    if (worker != self || self.isInterrupted()) {
                        return lines;
                    }
                }
                List<ObjectNode> messages = dataMessages(entry.path("message"), shift);
                if (!messages.isEmpty()) {
                    exchange.onMarketData(messages);
                    stream.broadcast(messages);
                    lines++;
                    linesReplayed.incrementAndGet();
                }
            }
        }
        return lines;
    }

    /**
     * How far a run moves the recorded timestamps, and how long it waits before its first message.
     *
     * @param shift whole minutes, so replayed bars still start at a full minute
     * @param delay with alignment: the time until {@code t + shift} equals the wall clock (under a minute)
     */
    record Shift(Duration shift, Duration delay) {

        /** {@code behind}: from the first recorded message to now. */
        static Shift of(Duration behind, boolean alignStart) {
            Duration whole = behind.truncatedTo(ChronoUnit.MINUTES);
            if (!alignStart || whole.equals(behind)) {
                return new Shift(whole, Duration.ZERO);
            }
            // Round up and start late by the difference: then each message is sent at its shifted time.
            Duration up = whole.plusMinutes(1);
            return new Shift(up, up.minus(behind));
        }
    }

    /** A file cut off by a crash ends without the gzip trailer; everything before it is still used. */
    private static @Nullable String readLine(BufferedReader reader) throws IOException {
        try {
            return reader.readLine();
        } catch (EOFException e) {
            return null;
        }
    }

    private static List<ObjectNode> dataMessages(JsonNode message, Duration shift) {
        List<ObjectNode> result = new ArrayList<>();
        for (JsonNode node : message) {
            if (node instanceof ObjectNode data
                    && DATA_TYPES.contains(data.path("T").asString(""))) {
                ObjectNode copy = data.deepCopy();
                if (!shift.isZero() && copy.path("t").isString()) {
                    try {
                        copy.put(
                                "t",
                                Instant.parse(copy.path("t").asString())
                                        .plus(shift)
                                        .toString());
                    } catch (java.time.format.DateTimeParseException e) {
                        // keep the recorded value
                    }
                }
                result.add(copy);
            }
        }
        return result;
    }
}
