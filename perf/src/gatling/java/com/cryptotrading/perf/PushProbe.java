package com.cryptotrading.perf;

import java.net.URI;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.net.http.WebSocket;
import java.nio.charset.StandardCharsets;
import java.security.SecureRandom;
import java.security.cert.X509Certificate;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionStage;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ThreadLocalRandom;
import java.util.concurrent.TimeUnit;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.IntStream;
import javax.net.ssl.SSLContext;
import javax.net.ssl.TrustManager;
import javax.net.ssl.X509TrustManager;

/**
 * Push continuity during a rolling upgrade (P9-T12, design.md 10.5): browser-like WebSocket clients on market-data that
 * reconnect the way the frontend does (shared/composables/useMarketStream.ts: a new one-time ticket, 1 s * 2^attempt
 * up to 30 s, +-20 %, subscribe again) and record every gap between two messages of one channel. At the end it prints,
 * per client and in total, the disconnects, the longest gap and every gap over the limit (user decision, 2026-12-13:
 * at most 5 s), and exits with 1 if there is one.
 *
 * <pre>./gradlew :perf:pushProbe</pre>
 *
 * Environment: PERF_PROBE_CLIENTS (default 20, spread over the traders perf-001...), PERF_PROBE_SECONDS (900),
 * PERF_PROBE_CHANNEL (book:BTC/USD),
 * PERF_PROBE_MAX_GAP_SECONDS (5), and those of {@link PerfConfig}.
 */
public final class PushProbe {

    private static final Pattern TICKET = Pattern.compile("\"ticket\"\\s*:\\s*\"([^\"]+)\"");
    private static final Pattern ACCESS_TOKEN = Pattern.compile("\"access_token\"\\s*:\\s*\"([^\"]+)\"");
    private static final Pattern REFRESH_TOKEN = Pattern.compile("\"refresh_token\"\\s*:\\s*\"([^\"]+)\"");
    /**
     * The channel whose gaps count. Default the BTC/USD order book: market-data pushes it every 500 ms while it changes
     * (several times a second with alpaca-mock's replay), whereas the ticker moves only with trades (one every ~17 s in
     * the replay), so a 5 s limit could not be checked on it.
     */
    private static final String CHANNEL = System.getenv().getOrDefault("PERF_PROBE_CHANNEL", "book:BTC/USD");

    private static final Duration TOKEN_REFRESH = Duration.ofMinutes(4);
    private static final Duration PING_EVERY = Duration.ofSeconds(15);

    private static final HttpClient HTTP = HttpClient.newBuilder()
            .sslContext(trustingContext())
            .connectTimeout(Duration.ofSeconds(10))
            .build();

    private PushProbe() {}

    public static void main(String[] args) throws InterruptedException {
        int clients = intEnv("PERF_PROBE_CLIENTS", 20);
        Duration duration = Duration.ofSeconds(intEnv("PERF_PROBE_SECONDS", 900));
        Duration maxGap = Duration.ofSeconds(intEnv("PERF_PROBE_MAX_GAP_SECONDS", 5));
        List<String> users = IntStream.rangeClosed(1, Math.min(clients, PerfConfig.TRADERS))
                .mapToObj(PerfConfig::trader)
                .toList();
        PerfUsers.ensure(users);
        List<PerfUsers.Tokens> tokens = PerfUsers.signIn(users);

        Instant end = Instant.now().plus(duration);
        List<Client> all = new ArrayList<>();
        List<Thread> threads = new ArrayList<>();
        for (int i = 0; i < clients; i++) {
            Client client = new Client(i + 1, tokens.get(i % tokens.size()), end);
            all.add(client);
            threads.add(Thread.ofVirtual().name("probe-" + (i + 1)).start(client::run));
        }
        System.out.printf(
                "%s %d clients on %s for %s, limit %d s%n",
                Instant.now(), clients, CHANNEL, duration, maxGap.toSeconds());
        for (Thread thread : threads) {
            thread.join();
        }

        int disconnects = 0;
        long longest = 0;
        int over = 0;
        for (Client client : all) {
            disconnects += client.disconnects;
            longest = Math.max(longest, client.longestGapMillis);
            List<String> big = client.gaps.stream()
                    .filter(gap -> gap.millis() > maxGap.toMillis())
                    .map(Gap::toString)
                    .toList();
            over += big.size();
            System.out.printf(
                    "client %2d: %6d messages, %d disconnects, longest gap %.1f s%s%n",
                    client.id,
                    client.messages,
                    client.disconnects,
                    client.longestGapMillis / 1000.0,
                    big.isEmpty() ? "" : ", over the limit: " + String.join("; ", big));
            client.reconnects.forEach(line -> System.out.println("    " + line));
        }
        System.out.printf(
                "TOTAL: %d clients, %d disconnects, longest gap %.1f s, %d gaps over %d s%n",
                clients, disconnects, longest / 1000.0, over, maxGap.toSeconds());
        System.exit(over == 0 ? 0 : 1);
    }

    /** A gap between two ticker messages, and whether a reconnect happened in it. */
    record Gap(Instant from, Instant to, boolean reconnected) {
        long millis() {
            return Duration.between(from, to).toMillis();
        }

        @Override
        public String toString() {
            return "%.1f s from %s%s".formatted(millis() / 1000.0, from, reconnected ? " (reconnect)" : "");
        }
    }

    private static final class Client implements WebSocket.Listener {

        final int id;
        final Instant end;
        String access;
        String refresh;
        Instant tokenAt = Instant.now();
        int messages;
        int disconnects;
        long longestGapMillis;
        final List<Gap> gaps = new ArrayList<>();
        final List<String> reconnects = new ArrayList<>();
        Instant lastMessage;
        boolean reconnectedSinceLast;
        CountDownLatch closed;
        final StringBuilder partial = new StringBuilder();

        Client(int id, PerfUsers.Tokens tokens, Instant end) {
            this.id = id;
            this.access = tokens.access();
            this.refresh = tokens.refresh();
            this.end = end;
        }

        void run() {
            int attempt = 0;
            while (Instant.now().isBefore(end)) {
                closed = new CountDownLatch(1);
                WebSocket socket;
                try {
                    socket = connect();
                } catch (RuntimeException e) {
                    attempt = backoff(attempt, "connect failed: " + rootMessage(e));
                    continue;
                }
                attempt = 0;
                socket.sendText("{\"op\":\"subscribe\",\"channels\":[\"" + CHANNEL + "\"]}", true);
                // Until the server closes the connection (rolling upgrade), the connection fails, or the time is up.
                while (Instant.now().isBefore(end)) {
                    try {
                        if (closed.await(PING_EVERY.toMillis(), TimeUnit.MILLISECONDS)) {
                            break;
                        }
                    } catch (InterruptedException e) {
                        Thread.currentThread().interrupt();
                        return;
                    }
                    socket.sendText("{\"op\":\"ping\"}", true);
                }
                if (closed.getCount() == 0 && Instant.now().isBefore(end)) {
                    disconnects++;
                    reconnectedSinceLast = true;
                    attempt = backoff(attempt, "disconnected");
                } else {
                    socket.abort();
                }
            }
        }

        /** The frontend's delay: 1 s * 2^attempt, at most 30 s, +-20 %. */
        int backoff(int attempt, String why) {
            long base = Math.min(30_000L, 1000L << Math.min(attempt, 5));
            long delay =
                    Math.round(base * (0.8 + 0.4 * ThreadLocalRandom.current().nextDouble()));
            synchronized (this) {
                reconnects.add("%s %s, retry in %d ms".formatted(Instant.now(), why, delay));
            }
            try {
                Thread.sleep(delay);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
            return attempt + 1;
        }

        WebSocket connect() {
            if (Duration.between(tokenAt, Instant.now()).compareTo(TOKEN_REFRESH) > 0) {
                refreshToken();
            }
            HttpResponse<String> ticket =
                    send(HttpRequest.newBuilder(URI.create(PerfConfig.BASE_URL + "/api/ws-ticket"))
                            .header("Authorization", "Bearer " + access)
                            .POST(HttpRequest.BodyPublishers.noBody())
                            .build());
            if (ticket.statusCode() != 200) {
                throw new IllegalStateException("ticket: HTTP " + ticket.statusCode());
            }
            String value = find(TICKET, ticket.body());
            return HTTP.newWebSocketBuilder()
                    .connectTimeout(Duration.ofSeconds(10))
                    .buildAsync(URI.create(PerfConfig.WS_BASE_URL + "/ws?ticket=" + value), this)
                    .join();
        }

        void refreshToken() {
            String form = "grant_type=refresh_token&client_id=web&refresh_token="
                    + URLEncoder.encode(refresh, StandardCharsets.UTF_8);
            HttpResponse<String> response = send(HttpRequest.newBuilder(URI.create(PerfConfig.TOKEN_URL))
                    .header("Content-Type", "application/x-www-form-urlencoded")
                    .POST(HttpRequest.BodyPublishers.ofString(form))
                    .build());
            if (response.statusCode() != 200) {
                throw new IllegalStateException("token refresh: HTTP " + response.statusCode());
            }
            access = find(ACCESS_TOKEN, response.body());
            refresh = find(REFRESH_TOKEN, response.body());
            tokenAt = Instant.now();
        }

        @Override
        public CompletionStage<?> onText(WebSocket socket, CharSequence data, boolean last) {
            partial.append(data);
            if (last) {
                String message = partial.toString();
                partial.setLength(0);
                if (message.contains("\"ch\":\"" + CHANNEL + "\"")) {
                    onTicker();
                }
            }
            socket.request(1);
            return null;
        }

        synchronized void onTicker() {
            Instant now = Instant.now();
            messages++;
            if (lastMessage != null) {
                Gap gap = new Gap(lastMessage, now, reconnectedSinceLast);
                longestGapMillis = Math.max(longestGapMillis, gap.millis());
                if (gap.millis() > 1000) {
                    gaps.add(gap);
                }
            }
            lastMessage = now;
            reconnectedSinceLast = false;
        }

        @Override
        public CompletionStage<?> onClose(WebSocket socket, int status, String reason) {
            closed.countDown();
            return CompletableFuture.completedFuture(null);
        }

        @Override
        public void onError(WebSocket socket, Throwable error) {
            closed.countDown();
        }
    }

    private static HttpResponse<String> send(HttpRequest request) {
        try {
            return HTTP.send(request, HttpResponse.BodyHandlers.ofString());
        } catch (java.io.IOException e) {
            throw new IllegalStateException(request.uri().getPath() + ": " + e.getMessage(), e);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException(e);
        }
    }

    private static String find(Pattern pattern, String text) {
        Matcher matcher = pattern.matcher(text);
        if (!matcher.find()) {
            throw new IllegalStateException("unexpected response: " + pattern.pattern());
        }
        return matcher.group(1);
    }

    private static String rootMessage(Throwable error) {
        Throwable root = error;
        while (root.getCause() != null) {
            root = root.getCause();
        }
        return root.getClass().getSimpleName() + ": " + root.getMessage();
    }

    private static int intEnv(String key, int fallback) {
        String value = System.getenv(key);
        return value == null || value.isBlank() ? fallback : Integer.parseInt(value);
    }

    /** The entry point's certificate is self-signed (P9-T06); this is a test client. */
    private static SSLContext trustingContext() {
        try {
            SSLContext context = SSLContext.getInstance("TLS");
            context.init(
                    null,
                    new TrustManager[] {
                        new X509TrustManager() {
                            @Override
                            public void checkClientTrusted(X509Certificate[] chain, String authType) {}

                            @Override
                            public void checkServerTrusted(X509Certificate[] chain, String authType) {}

                            @Override
                            public X509Certificate[] getAcceptedIssuers() {
                                return new X509Certificate[0];
                            }
                        }
                    },
                    new SecureRandom());
            return context;
        } catch (java.security.GeneralSecurityException e) {
            throw new IllegalStateException(e);
        }
    }
}
