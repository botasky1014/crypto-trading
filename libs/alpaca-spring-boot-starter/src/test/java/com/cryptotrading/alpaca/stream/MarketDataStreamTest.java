package com.cryptotrading.alpaca.stream;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.awaitility.Awaitility.await;

import com.cryptotrading.alpaca.config.AlpacaLiveEndpointException;
import com.cryptotrading.alpaca.model.Symbol;
import com.cryptotrading.alpaca.model.stream.MinuteBar;
import com.cryptotrading.alpaca.model.stream.OrderbookUpdate;
import com.cryptotrading.alpaca.model.stream.QuoteTick;
import com.cryptotrading.alpaca.model.stream.TradeTick;
import java.io.BufferedReader;
import java.io.InputStreamReader;
import java.math.BigDecimal;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Set;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.TimeUnit;
import java.util.zip.GZIPInputStream;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

@ExtendWith(OutputCaptureExtension.class)
class MarketDataStreamTest extends StreamTestSupport {

    private static final Symbol BTC = Symbol.parse("BTC/USD");
    private static final Symbol ETH = Symbol.parse("ETH/USD");
    private static final Symbol SOL = Symbol.parse("SOL/USD");

    private final JsonMapper json = JsonMapper.builder().build();
    private final Received received = new Received();
    private MarketDataStream stream;

    @AfterEach
    void stopStream() {
        if (stream != null) {
            stream.stop();
        }
    }

    private MarketDataStream start(Symbol... symbols) {
        stream = new MarketDataStream(properties, meters);
        stream.addListener(received);
        stream.setSymbols(List.of(symbols));
        stream.start();
        return stream;
    }

    private void awaitConnected() {
        await().atMost(Duration.ofSeconds(5)).until(() -> stream.state() == StreamState.CONNECTED);
    }

    @Test
    void connectsAuthenticatesSubscribesAndDecodes(CapturedOutput output) {
        start(BTC, ETH);
        awaitConnected();
        await().atMost(Duration.ofSeconds(5))
                .until(() -> stream.confirmedSubscriptions()
                                .getOrDefault("bars", List.of())
                                .size()
                        == 2);

        JsonNode auth = json.readTree(server.receivedMarketData.get(0));
        assertThat(auth.path("action").asString()).isEqualTo("auth");
        assertThat(auth.path("key").asString()).isEqualTo(FakeAlpacaStreamServer.KEY_ID);
        JsonNode subscribe = json.readTree(server.receivedMarketData.get(1));
        assertThat(subscribe.path("action").asString()).isEqualTo("subscribe");
        for (String channel : MarketDataStream.CHANNELS) {
            assertThat(subscribe.path(channel).toString()).isEqualTo("[\"BTC/USD\",\"ETH/USD\"]");
        }
        assertThat(stream.confirmedSubscriptions())
                .containsEntry("trades", List.of("BTC/USD", "ETH/USD"))
                .containsEntry("orderbooks", List.of("BTC/USD", "ETH/USD"));
        assertThat(received.connected).hasSize(1);

        // Several messages in one array, numbers as JSON numbers (crypto stream page).
        server.pushMarketData("""
                [{"T":"t","S":"BTC/USD","p":97010.5,"s":0.0012,"t":"2026-12-02T09:30:00.123456789Z","i":36993,"tks":"B"},
                 {"T":"q","S":"BTC/USD","bp":97002.1,"bs":0.8132,"ap":97010.5,"as":0.42,"t":"2026-12-02T09:30:00.2Z"},
                 {"T":"o","S":"BTC/USD","t":"2026-12-02T09:30:00.3Z","b":[{"p":97002.1,"s":0.8132}],"a":[{"p":97010.5,"s":0}],"r":true},
                 {"T":"o","S":"BTC/USD","t":"2026-12-02T09:30:00.35Z","b":[],"a":[{"p":97011,"s":0.5}]},
                 {"T":"b","S":"ETH/USD","o":3600.4,"h":3605,"l":3599.9,"c":3601.25,"v":12.5,"t":"2026-12-02T09:29:00Z","n":42,"vw":3602.1},
                 {"T":"zz","S":"BTC/USD"}]
                """);
        await().atMost(Duration.ofSeconds(5)).until(() -> received.bars.size() == 1);

        TradeTick trade = received.trades.getFirst();
        assertThat(trade.symbol()).isEqualTo("BTC/USD");
        assertThat(trade.price()).isEqualTo(new BigDecimal("97010.5"));
        assertThat(trade.size()).isEqualTo(new BigDecimal("0.0012"));
        assertThat(trade.time()).isEqualTo(Instant.parse("2026-12-02T09:30:00.123456789Z"));
        assertThat(trade.id()).isEqualTo(36993);
        assertThat(trade.takerSide()).isEqualTo("B");
        QuoteTick quote = received.quotes.getFirst();
        assertThat(quote.askSize()).isEqualTo(new BigDecimal("0.42"));
        OrderbookUpdate book = received.books.getFirst();
        assertThat(book.reset()).isTrue();
        assertThat(book.asks().getFirst().size()).isEqualTo(new BigDecimal("0"));
        // An update without "r" is not a reset (P2-T07).
        OrderbookUpdate update = received.books.get(1);
        assertThat(update.reset()).isFalse();
        assertThat(update.bids()).isEmpty();
        assertThat(update.asks().getFirst().price()).isEqualTo(new BigDecimal("97011"));
        MinuteBar bar = received.bars.getFirst();
        assertThat(bar.symbol()).isEqualTo("ETH/USD");
        assertThat(bar.close()).isEqualTo(new BigDecimal("3601.25"));
        assertThat(bar.tradeCount()).isEqualTo(42);
        assertThat(messages(MarketDataStream.NAME, "trade")).isEqualTo(1);
        assertThat(messages(MarketDataStream.NAME, "other")).isEqualTo(1);
        assertThat(output).doesNotContain(FakeAlpacaStreamServer.SECRET_KEY);
    }

    @Test
    void reconnectsWithBackoffAndSubscribesAgain() {
        start(BTC, ETH);
        awaitConnected();

        long dropped = System.nanoTime();
        server.closeAll();
        await().atMost(Duration.ofSeconds(5)).until(() -> server.marketDataConnections.get() == 2);
        long firstDelay = TimeUnit.NANOSECONDS.toMillis(server.connectionTimes.get(1) - dropped);
        awaitConnected();
        await().atMost(Duration.ofSeconds(5))
                .until(() -> server.subscriptions().get("quotes").size() == 2);

        dropped = System.nanoTime();
        server.dropAll();
        await().atMost(Duration.ofSeconds(5)).until(() -> server.marketDataConnections.get() == 3);
        long secondDelay = TimeUnit.NANOSECONDS.toMillis(server.connectionTimes.get(2) - dropped);
        awaitConnected();
        await().atMost(Duration.ofSeconds(5))
                .until(() -> server.subscriptions().get("bars").equals(Set.of("BTC/USD", "ETH/USD")));

        // 200 ms ± 20% after the first loss; the counter is reset once connected again.
        assertThat(firstDelay).isBetween(150L, 1_000L);
        assertThat(secondDelay).isBetween(150L, 1_000L);
        assertThat(reconnects(MarketDataStream.NAME, "closed") + reconnects(MarketDataStream.NAME, "error"))
                .isEqualTo(2);
        assertThat(received.connected).hasSize(3);
        assertThat(stream.consecutiveFailures()).isZero();
    }

    @Test
    void backoffDoublesWhileTheServerStaysUnreachable() throws Exception {
        start(BTC);
        awaitConnected();
        server.close();

        await().atMost(Duration.ofSeconds(10)).until(() -> stream.consecutiveFailures() >= 4);
        assertThat(stream.state()).isNotEqualTo(StreamState.CONNECTED);
        assertThat(stream.lastError()).isNotNull();
        assertThat(reconnects(MarketDataStream.NAME, "connect_failed")).isGreaterThanOrEqualTo(3);
    }

    @Test
    void silenceTriggersAReconnect() {
        properties.getStreams().setIdleTimeout(Duration.ofSeconds(1));
        properties.getStreams().setPingInterval(Duration.ZERO);
        start(BTC);
        awaitConnected();

        // The open connection now gets nothing; new connections are not answered either.
        server.silent = true;
        await().atMost(Duration.ofSeconds(5)).until(() -> reconnects(MarketDataStream.NAME, "idle") >= 1);
        assertThat(stream.lastError()).startsWith("idle");

        server.silent = false;
        await().atMost(Duration.ofSeconds(10)).until(() -> stream.state() == StreamState.CONNECTED);
    }

    @Test
    void pongsKeepAQuietStreamAlive() throws InterruptedException {
        properties.getStreams().setIdleTimeout(Duration.ofSeconds(1));
        properties.getStreams().setPingInterval(Duration.ofMillis(200));
        start(BTC);
        awaitConnected();

        Thread.sleep(3_000);

        assertThat(stream.state()).isEqualTo(StreamState.CONNECTED);
        assertThat(server.marketDataConnections.get()).isEqualTo(1);
        assertThat(reconnects(MarketDataStream.NAME, "idle")).isZero();
    }

    @Test
    void subscriptionChangesSendOnlyTheDifference() {
        start(BTC, ETH);
        awaitConnected();
        await().atMost(Duration.ofSeconds(5)).until(() -> server.receivedMarketData.size() == 2);

        stream.setSymbols(List.of(ETH, SOL));
        await().atMost(Duration.ofSeconds(5)).until(() -> server.receivedMarketData.size() == 4);
        stream.setSymbols(List.of(ETH, SOL));

        JsonNode unsubscribe = json.readTree(server.receivedMarketData.get(2));
        JsonNode subscribe = json.readTree(server.receivedMarketData.get(3));
        assertThat(unsubscribe.path("action").asString()).isEqualTo("unsubscribe");
        assertThat(subscribe.path("action").asString()).isEqualTo("subscribe");
        for (String channel : MarketDataStream.CHANNELS) {
            assertThat(unsubscribe.path(channel).toString()).isEqualTo("[\"BTC/USD\"]");
            assertThat(subscribe.path(channel).toString()).isEqualTo("[\"SOL/USD\"]");
        }
        await().atMost(Duration.ofSeconds(5))
                .until(() -> stream.confirmedSubscriptions().get("trades").equals(List.of("ETH/USD", "SOL/USD")));
        assertThat(server.receivedMarketData).hasSize(4);
        assertThat(stream.symbols()).containsExactly(ETH, SOL);
    }

    @Test
    void symbolsSetBeforeConnectingAreSubscribedOnce() {
        stream = new MarketDataStream(properties, meters);
        stream.start();
        awaitConnected();
        assertThat(server.receivedMarketData).hasSize(1);

        stream.setSymbols(List.of(BTC));

        await().atMost(Duration.ofSeconds(5))
                .until(() -> server.subscriptions().get("trades").contains("BTC/USD"));
    }

    @Test
    void wrongKeyKeepsRetrying() {
        properties.setSecretKey("wrong");
        start(BTC);

        await().atMost(Duration.ofSeconds(5)).until(() -> reconnects(MarketDataStream.NAME, "auth_failed") >= 2);
        assertThat(stream.state()).isNotEqualTo(StreamState.CONNECTED);
        assertThat(stream.lastError()).contains("402");
    }

    @Test
    void failingListenerDoesNotStopTheStream() {
        start(BTC);
        stream.addListener(new MarketDataListener() {
            @Override
            public void onTrade(TradeTick trade) {
                throw new IllegalStateException("listener bug");
            }
        });
        awaitConnected();

        server.pushMarketData(
                "[{\"T\":\"t\",\"S\":\"BTC/USD\",\"p\":1,\"s\":1,\"t\":\"2026-12-02T09:30:00Z\",\"i\":1,\"tks\":\"S\"}]");
        server.pushMarketData(
                "[{\"T\":\"t\",\"S\":\"BTC/USD\",\"p\":2,\"s\":1,\"t\":\"2026-12-02T09:30:01Z\",\"i\":2,\"tks\":\"S\"}]");

        await().atMost(Duration.ofSeconds(5)).until(() -> received.trades.size() == 2);
        assertThat(stream.state()).isEqualTo(StreamState.CONNECTED);
    }

    @Test
    void recordsRawMessagesAsGzippedJsonLines(@TempDir Path directory) throws Exception {
        properties.getRecording().setEnabled(true);
        properties.getRecording().setDirectory(directory);
        start(BTC);
        awaitConnected();
        String trade =
                "[{\"T\":\"t\",\"S\":\"BTC/USD\",\"p\":97010.5,\"s\":0.0012,\"t\":\"2026-12-02T09:30:00Z\",\"i\":7,\"tks\":\"B\"}]";
        server.pushMarketData(trade);
        await().atMost(Duration.ofSeconds(5)).until(() -> received.trades.size() == 1);
        Path file = stream.recordingFile();

        stream.stop();

        assertThat(file).isNotNull().hasParent(directory);
        assertThat(file.getFileName().toString()).matches("market-data-\\d{8}-\\d{6}\\.jsonl\\.gz");
        List<String> lines;
        try (BufferedReader reader = new BufferedReader(
                new InputStreamReader(new GZIPInputStream(Files.newInputStream(file)), StandardCharsets.UTF_8))) {
            lines = reader.lines().toList();
        }
        // connected, authenticated, subscription, the trade
        assertThat(lines).hasSize(4);
        JsonNode last = json.readTree(lines.getLast());
        assertThat(Instant.parse(last.path("receivedAt").asString())).isBefore(Instant.now());
        assertThat(last.path("message").toString())
                .isEqualTo(json.readTree(trade).toString());
        assertThat(json.readTree(lines.getFirst())
                        .path("message")
                        .get(0)
                        .path("msg")
                        .asString())
                .isEqualTo("connected");
    }

    @Test
    void liveAddressIsRefused() {
        properties.setMarketDataStreamUrl(URI.create("wss://stream.data.alpaca.markets/v1beta3/crypto/us"));
        properties.setTradeUpdatesStreamUrl(URI.create("wss://api.alpaca.markets/stream"));
        stream = new MarketDataStream(properties, meters);

        assertThatThrownBy(stream::start).isInstanceOf(AlpacaLiveEndpointException.class);
        assertThat(stream.isRunning()).isFalse();
    }

    @Test
    void stopClosesTheConnectionAndDoesNotReconnect() throws InterruptedException {
        start(BTC);
        awaitConnected();

        stream.stop();
        Thread.sleep(600);

        assertThat(stream.state()).isEqualTo(StreamState.DISCONNECTED);
        assertThat(stream.isRunning()).isFalse();
        assertThat(server.marketDataConnections.get()).isEqualTo(1);
        assertThat(server.subscriptions()).isEmpty();
    }

    static final class Received implements MarketDataListener {
        final List<TradeTick> trades = new CopyOnWriteArrayList<>();
        final List<QuoteTick> quotes = new CopyOnWriteArrayList<>();
        final List<OrderbookUpdate> books = new CopyOnWriteArrayList<>();
        final List<MinuteBar> bars = new CopyOnWriteArrayList<>();
        final List<Instant> connected = new CopyOnWriteArrayList<>();

        @Override
        public void onTrade(TradeTick trade) {
            trades.add(trade);
        }

        @Override
        public void onQuote(QuoteTick quote) {
            quotes.add(quote);
        }

        @Override
        public void onOrderbook(OrderbookUpdate orderbook) {
            books.add(orderbook);
        }

        @Override
        public void onBar(MinuteBar bar) {
            bars.add(bar);
        }

        @Override
        public void onConnected() {
            connected.add(Instant.now());
        }
    }
}
