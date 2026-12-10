package com.cryptotrading.alpaca.stream;

import com.cryptotrading.alpaca.AlpacaMetrics;
import com.cryptotrading.alpaca.config.AlpacaLiveGuard;
import com.cryptotrading.alpaca.config.AlpacaProperties;
import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.MeterRegistry;
import java.io.ByteArrayOutputStream;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.WebSocket;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.Instant;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionStage;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ThreadLocalRandom;
import java.util.concurrent.TimeUnit;
import org.jspecify.annotations.Nullable;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * A WebSocket stream that stays connected (design.md 5.2.3): connect → authenticate → subscribe; reconnect
 * after a close, an error or {@code alpaca.streams.idle-timeout} without any frame, with exponential backoff
 * ({@code initial-backoff}, doubling, at most {@code max-backoff}, ± {@code backoff-jitter-percent});
 * after a reconnect the subclass authenticates and subscribes again. The client sends WebSocket pings
 * ({@code ping-interval}); their pongs count as traffic.
 *
 * <p>Uses the JDK {@link WebSocket}. Text and binary frames are both decoded as UTF-8 text. Messages are
 * handled one at a time on the WebSocket's thread: listeners must return quickly. Only one connection is
 * open at a time; callbacks of an old connection are ignored.
 *
 * <p>Metrics: {@code md.ws.reconnect} (Prometheus {@code md_ws_reconnect_total}) with tags {@code stream} and
 * {@code reason} ({@code closed}, {@code error}, {@code idle}, {@code connect_failed}, {@code auth_failed},
 * {@code server_error}); {@code md.ws.messages} ({@code md_ws_messages_total}) with tags {@code stream} and
 * {@code type}, whose rate is the message rate.
 */
public abstract class AlpacaStream implements AutoCloseable {

    private static final Logger log = LoggerFactory.getLogger(AlpacaStream.class);

    private final String name;
    private final URI uri;
    private final AlpacaProperties properties;
    private final @Nullable MeterRegistry meterRegistry;
    private final HttpClient httpClient;
    private final Map<String, Counter> counters = new ConcurrentHashMap<>();
    private final Object lock = new Object();

    // Guarded by lock.
    private boolean running;
    private StreamState state = StreamState.DISCONNECTED;
    private @Nullable Connection connection;
    private long generation;
    private int failures;
    private @Nullable ScheduledExecutorService scheduler;

    private volatile long lastActivityNanos = System.nanoTime();
    private volatile @Nullable Instant connectedSince;
    private volatile @Nullable String lastError;

    protected AlpacaStream(String name, URI uri, AlpacaProperties properties, @Nullable MeterRegistry meterRegistry) {
        this.name = name;
        this.uri = uri;
        this.properties = properties;
        this.meterRegistry = meterRegistry;
        // The reconnect series exist before the first reconnect (design.md 9.3 metrics are always present, P8-T04).
        AlpacaMetrics.RECONNECT_REASONS.forEach(reason -> counter(AlpacaMetrics.WS_RECONNECT, "reason", reason));
        this.httpClient = HttpClient.newBuilder()
                .connectTimeout(properties.getTimeouts().getConnect())
                .build();
    }

    // ---- lifecycle ----

    /** Opens the connection and keeps it open until {@link #stop()}. Does nothing when already running. */
    public final void start() {
        synchronized (lock) {
            if (running) {
                return;
            }
            AlpacaLiveGuard.check(properties);
            running = true;
            failures = 0;
            ScheduledExecutorService executor = Executors.newSingleThreadScheduledExecutor(
                    Thread.ofPlatform().daemon().name("alpaca-" + name).factory());
            scheduler = executor;
            AlpacaProperties.Streams settings = properties.getStreams();
            long checkMillis = Math.max(50, settings.getIdleTimeout().toMillis() / 4);
            var _ = executor.scheduleWithFixedDelay(
                    () -> guarded(this::checkIdle), checkMillis, checkMillis, TimeUnit.MILLISECONDS);
            long pingMillis = settings.getPingInterval().toMillis();
            if (pingMillis > 0) {
                var _ = executor.scheduleWithFixedDelay(
                        () -> guarded(this::ping), pingMillis, pingMillis, TimeUnit.MILLISECONDS);
            }
            onStart();
            connect();
        }
        log.info("Alpaca {} stream started ({})", name, uri);
    }

    /** Closes the connection; no reconnect. */
    public final void stop() {
        Connection closing;
        synchronized (lock) {
            if (!running) {
                return;
            }
            running = false;
            generation++;
            closing = connection;
            connection = null;
            state = StreamState.DISCONNECTED;
            connectedSince = null;
            ScheduledExecutorService executor = scheduler;
            scheduler = null;
            if (executor != null) {
                executor.shutdownNow();
            }
        }
        if (closing != null) {
            closing.close();
        }
        onDisconnected();
        onStop();
        log.info("Alpaca {} stream stopped", name);
    }

    @Override
    public void close() {
        stop();
    }

    // ---- state ----

    public String name() {
        return name;
    }

    public boolean isRunning() {
        synchronized (lock) {
            return running;
        }
    }

    public StreamState state() {
        synchronized (lock) {
            return state;
        }
    }

    /** Since when the current connection is ready; null when not connected. */
    public @Nullable Instant connectedSince() {
        return connectedSince;
    }

    /** Reason of the last disconnect, e.g. {@code idle: no frame for PT30S}. */
    public @Nullable String lastError() {
        return lastError;
    }

    /** Failed attempts since the last successful connection. */
    public int consecutiveFailures() {
        synchronized (lock) {
            return failures;
        }
    }

    protected AlpacaProperties properties() {
        return properties;
    }

    // ---- hooks of the protocol ----

    /** The WebSocket is open: e.g. send the authentication. */
    protected abstract void onOpen(Connection connection);

    /** One complete message (text, or a binary frame decoded as UTF-8). */
    protected abstract void onMessage(Connection connection, String message);

    /** The connection was lost or closed; forget per-connection state. Called with no lock held. */
    protected void onDisconnected() {}

    protected void onStart() {}

    protected void onStop() {}

    /** The subclass finished authenticating (and subscribing): the stream is {@link StreamState#CONNECTED}. */
    protected final void connected(Connection current) {
        synchronized (lock) {
            if (!running || current.generation != generation) {
                return;
            }
            state = StreamState.CONNECTED;
            failures = 0;
            connectedSince = Instant.now();
        }
        log.info("Alpaca {} stream connected", name);
    }

    /** Drops the connection and reconnects after the backoff delay. */
    protected final void reconnect(Connection current, String reason, String detail) {
        connectionLost(current.generation, reason, detail);
    }

    /** Counts a received message for {@code md.ws.messages}. */
    protected final void countMessage(String type) {
        count(AlpacaMetrics.WS_MESSAGES, "type", type);
    }

    // ---- connecting ----

    private void connect() {
        long attempt;
        synchronized (lock) {
            if (!running) {
                return;
            }
            attempt = ++generation;
            state = StreamState.CONNECTING;
            lastActivityNanos = System.nanoTime();
        }
        CompletableFuture<WebSocket> opening = httpClient
                .newWebSocketBuilder()
                .connectTimeout(properties.getTimeouts().getConnect())
                .buildAsync(uri, new Listener(attempt));
        var _ = opening.whenComplete((socket, failure) -> {
            if (failure != null) {
                connectionLost(attempt, "connect_failed", String.valueOf(failure.getMessage()));
            }
        });
    }

    private void connectionLost(long lostGeneration, String reason, String detail) {
        Connection lost;
        Duration delay;
        synchronized (lock) {
            if (!running || lostGeneration != generation) {
                return;
            }
            generation++;
            lost = connection;
            connection = null;
            state = StreamState.DISCONNECTED;
            connectedSince = null;
            lastError = reason + ": " + detail;
            failures++;
            delay = backoff(failures, properties.getStreams());
            ScheduledExecutorService executor = scheduler;
            if (executor != null) {
                var _ = executor.schedule(() -> guarded(this::connect), delay.toMillis(), TimeUnit.MILLISECONDS);
            }
        }
        if (lost != null) {
            lost.abort();
        }
        count(AlpacaMetrics.WS_RECONNECT, "reason", reason);
        log.warn("Alpaca {} stream disconnected ({}: {}); reconnecting in {}", name, reason, detail, delay);
        onDisconnected();
    }

    /** Delay before attempt {@code failures}: initial × 2^(failures − 1), at most max, ± jitter. */
    static Duration backoff(int failures, AlpacaProperties.Streams settings) {
        long initial = settings.getInitialBackoff().toMillis();
        long max = settings.getMaxBackoff().toMillis();
        int doublings = Math.min(Math.max(failures - 1, 0), 30);
        long base = Math.min(max, initial << doublings);
        double jitter = settings.getBackoffJitterPercent() / 100.0;
        double factor = 1 + ThreadLocalRandom.current().nextDouble(-jitter, jitter + Double.MIN_VALUE);
        return Duration.ofMillis(Math.round(base * factor));
    }

    private void checkIdle() {
        long idle;
        long current;
        synchronized (lock) {
            if (!running || state == StreamState.DISCONNECTED) {
                return;
            }
            idle = System.nanoTime() - lastActivityNanos;
            current = generation;
        }
        Duration timeout = properties.getStreams().getIdleTimeout();
        if (idle > timeout.toNanos()) {
            connectionLost(current, "idle", "no frame for " + timeout);
        }
    }

    private void ping() {
        Connection current;
        synchronized (lock) {
            current = connection;
        }
        if (current != null) {
            current.ping();
        }
    }

    /** A failing scheduled task must not cancel its later runs. */
    private void guarded(Runnable task) {
        try {
            task.run();
        } catch (RuntimeException e) {
            log.warn("Alpaca {} stream task failed: {}", name, e.toString());
        }
    }

    private void touch() {
        lastActivityNanos = System.nanoTime();
    }

    private void count(String metric, String tag, String value) {
        Counter counter = counter(metric, tag, value);
        if (counter != null) {
            counter.increment();
        }
    }

    private @Nullable Counter counter(String metric, String tag, String value) {
        MeterRegistry registry = meterRegistry;
        if (registry == null) {
            return null;
        }
        return counters.computeIfAbsent(
                metric + "/" + value,
                key -> Counter.builder(metric)
                        .tag("stream", name)
                        .tag(tag, value)
                        .register(registry));
    }

    private void handle(Connection current, String message) {
        synchronized (lock) {
            if (!running || current.generation != generation) {
                return;
            }
        }
        try {
            onMessage(current, message);
        } catch (RuntimeException e) {
            log.warn("Alpaca {} stream could not handle a message: {}", name, e.toString());
        }
    }

    // ---- the WebSocket ----

    /** One open WebSocket. Sends are queued, because the JDK WebSocket allows one outstanding send. */
    protected static final class Connection {

        private final long generation;
        private final WebSocket socket;
        private CompletableFuture<?> sends = CompletableFuture.completedFuture(null);

        private Connection(long generation, WebSocket socket) {
            this.generation = generation;
            this.socket = socket;
        }

        /** Sends a text message. Never logged by this class: it may carry the API key. */
        public synchronized void send(String text) {
            sends = sends.handle((result, failure) -> null).thenCompose(ignored -> socket.sendText(text, true));
        }

        synchronized void ping() {
            sends = sends.handle((result, failure) -> null)
                    .thenCompose(ignored -> socket.sendPing(ByteBuffer.allocate(0)));
        }

        void close() {
            try {
                socket.sendClose(WebSocket.NORMAL_CLOSURE, "stopped").get(1, TimeUnit.SECONDS);
            } catch (Exception e) {
                // closing anyway
            } finally {
                socket.abort();
            }
        }

        void abort() {
            socket.abort();
        }
    }

    private final class Listener implements WebSocket.Listener {

        private final long attempt;
        private final StringBuilder text = new StringBuilder();
        private final ByteArrayOutputStream binary = new ByteArrayOutputStream();
        private @Nullable Connection current;

        Listener(long attempt) {
            this.attempt = attempt;
        }

        @Override
        public void onOpen(WebSocket socket) {
            Connection opened = new Connection(attempt, socket);
            synchronized (lock) {
                if (!running || attempt != generation) {
                    socket.abort();
                    return;
                }
                connection = opened;
            }
            current = opened;
            touch();
            try {
                AlpacaStream.this.onOpen(opened);
            } catch (RuntimeException e) {
                log.warn("Alpaca {} stream could not start the session: {}", name, e.toString());
            }
            socket.request(1);
        }

        @Override
        public @Nullable CompletionStage<?> onText(WebSocket socket, CharSequence data, boolean last) {
            touch();
            text.append(data);
            if (last) {
                String message = text.toString();
                text.setLength(0);
                deliver(message);
            }
            socket.request(1);
            return null;
        }

        @Override
        public @Nullable CompletionStage<?> onBinary(WebSocket socket, ByteBuffer data, boolean last) {
            touch();
            byte[] bytes = new byte[data.remaining()];
            data.get(bytes);
            binary.writeBytes(bytes);
            if (last) {
                String message = binary.toString(StandardCharsets.UTF_8);
                binary.reset();
                deliver(message);
            }
            socket.request(1);
            return null;
        }

        @Override
        public @Nullable CompletionStage<?> onPing(WebSocket socket, ByteBuffer message) {
            touch();
            socket.request(1);
            return null;
        }

        @Override
        public @Nullable CompletionStage<?> onPong(WebSocket socket, ByteBuffer message) {
            touch();
            socket.request(1);
            return null;
        }

        @Override
        public @Nullable CompletionStage<?> onClose(WebSocket socket, int statusCode, String reason) {
            connectionLost(attempt, "closed", statusCode + (reason.isEmpty() ? "" : " " + reason));
            return null;
        }

        @Override
        public void onError(WebSocket socket, Throwable error) {
            connectionLost(attempt, "error", error.toString());
        }

        private void deliver(String message) {
            Connection open = current;
            if (open != null) {
                handle(open, message);
            }
        }
    }
}
