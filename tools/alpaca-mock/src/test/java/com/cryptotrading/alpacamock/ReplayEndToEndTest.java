package com.cryptotrading.alpacamock;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;

import com.cryptotrading.alpaca.model.Symbol;
import com.cryptotrading.alpaca.model.stream.MinuteBar;
import com.cryptotrading.alpaca.model.stream.OrderbookUpdate;
import com.cryptotrading.alpaca.model.stream.QuoteTick;
import com.cryptotrading.alpaca.model.stream.TradeTick;
import com.cryptotrading.alpaca.model.stream.TradeUpdate;
import com.cryptotrading.alpaca.model.stream.TradeUpdateEvent;
import com.cryptotrading.alpaca.model.trading.OrderSide;
import com.cryptotrading.alpaca.model.trading.PlaceOrderRequest;
import com.cryptotrading.alpaca.model.trading.TimeInForce;
import com.cryptotrading.alpaca.stream.MarketDataListener;
import com.cryptotrading.alpaca.stream.MarketDataStream;
import com.cryptotrading.alpaca.stream.StreamState;
import com.cryptotrading.alpaca.stream.TradeUpdatesStream;
import java.io.IOException;
import java.io.OutputStream;
import java.io.UncheckedIOException;
import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.List;
import java.util.Set;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.zip.GZIPOutputStream;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.context.TestPropertySource;

/**
 * Replay of a small recording in the format of docs/alpaca-mock/replay-format.md: data reaches the stream
 * subscribers with shifted timestamps, the REST market data and the matching engine.
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@TestPropertySource(locations = "classpath:mock-test.properties")
class ReplayEndToEndTest {

    private static final Symbol BTC = Symbol.parse("BTC/USD");
    private static final Instant RECORDED = Instant.parse("2026-11-01T10:00:00Z");

    /** Control messages, a book with quote and bar, a trade, then the ask drops to 95000 three seconds in. */
    private static final List<String> LINES = List.of(
            line(0, "[{\"T\":\"success\",\"msg\":\"connected\"},{\"T\":\"success\",\"msg\":\"authenticated\"}]"),
            line(
                    100,
                    "[{\"T\":\"o\",\"S\":\"BTC/USD\",\"t\":\"2026-11-01T10:00:00.1Z\",\"b\":[{\"p\":97000,\"s\":1}],"
                            + "\"a\":[{\"p\":97010,\"s\":1}],\"r\":true},"
                            + "{\"T\":\"q\",\"S\":\"BTC/USD\",\"t\":\"2026-11-01T10:00:00.1Z\",\"bp\":97000,\"bs\":1,"
                            + "\"ap\":97010,\"as\":1},"
                            + "{\"T\":\"b\",\"S\":\"BTC/USD\",\"t\":\"2026-11-01T10:00:00Z\",\"o\":97000,\"h\":97012.5,"
                            + "\"l\":96990,\"c\":97005,\"v\":1.25,\"n\":12,\"vw\":97001.1}]"),
            line(
                    1500,
                    "[{\"T\":\"t\",\"S\":\"BTC/USD\",\"t\":\"2026-11-01T10:00:01.5Z\",\"p\":97005,\"s\":0.01,"
                            + "\"i\":4211,\"tks\":\"B\"}]"),
            line(
                    3000,
                    "[{\"T\":\"o\",\"S\":\"BTC/USD\",\"t\":\"2026-11-01T10:00:03Z\",\"b\":[],"
                            + "\"a\":[{\"p\":97010,\"s\":0},{\"p\":95000,\"s\":0.5}]}]"));

    private static final Path RECORDING = writeRecording();

    @LocalServerPort
    private int port;

    private MarketDataStream marketStream;
    private TradeUpdatesStream tradeStream;

    @DynamicPropertySource
    static void replayFile(DynamicPropertyRegistry registry) {
        registry.add("mock.replay.enabled", () -> "true");
        registry.add("mock.replay.file", () -> RECORDING.toUri().toString());
        registry.add("mock.replay.loop", () -> "false");
        // Start at once (not on the next aligned second within a minute).
        registry.add("mock.replay.align-start", () -> "false");
    }

    @AfterEach
    void stop() {
        marketStream.stop();
        tradeStream.stop();
    }

    @Test
    void replaysIntoTheStreamTheRestApiAndTheMatchingEngine() {
        MockClients clients = new MockClients(port);
        // The replay starts with the application; wait for that first run (about 3 seconds) to end.
        awaitReplayFinished(clients);
        List<OrderbookUpdate> books = new CopyOnWriteArrayList<>();
        List<QuoteTick> quotes = new CopyOnWriteArrayList<>();
        List<MinuteBar> bars = new CopyOnWriteArrayList<>();
        List<TradeTick> trades = new CopyOnWriteArrayList<>();
        marketStream = clients.marketDataStream();
        marketStream.addListener(new MarketDataListener() {
            @Override
            public void onOrderbook(OrderbookUpdate orderbook) {
                books.add(orderbook);
            }

            @Override
            public void onQuote(QuoteTick quote) {
                quotes.add(quote);
            }

            @Override
            public void onBar(MinuteBar bar) {
                bars.add(bar);
            }

            @Override
            public void onTrade(TradeTick trade) {
                trades.add(trade);
            }
        });
        marketStream.setSymbols(Set.of(BTC));
        marketStream.start();
        List<TradeUpdate> updates = new CopyOnWriteArrayList<>();
        tradeStream = clients.tradeUpdatesStream();
        tradeStream.addListener(updates::add);
        tradeStream.start();
        await().atMost(Duration.ofSeconds(5))
                .until(() -> marketStream.state() == StreamState.CONNECTED
                        && tradeStream.state() == StreamState.CONNECTED
                        && !marketStream.confirmedSubscriptions().isEmpty());

        // The replay ran at startup already; a reset starts it again from the first line.
        clients.reset();
        await().atMost(Duration.ofSeconds(5)).until(() -> !books.isEmpty());
        clients.trading.placeOrder(PlaceOrderRequest.limit(
                BTC, OrderSide.BUY, new BigDecimal("0.1"), new BigDecimal("96000"), TimeInForce.GTC, "replay-1"));

        // Three seconds into the recording the ask drops through the limit.
        await().atMost(Duration.ofSeconds(10))
                .until(() -> updates.stream().anyMatch(u -> u.event() == TradeUpdateEvent.FILL));
        assertThat(updates)
                .extracting(TradeUpdate::event)
                .containsExactly(TradeUpdateEvent.PENDING_NEW, TradeUpdateEvent.NEW, TradeUpdateEvent.FILL);
        assertThat(updates.getLast().price()).isEqualByComparingTo("96000");

        // The book left by the first run (sent on subscribing), the replayed snapshot, then the update.
        await().atMost(Duration.ofSeconds(5)).until(() -> books.size() == 3);
        assertThat(books).extracting(OrderbookUpdate::reset).containsExactly(true, true, false);
        assertThat(books.get(1).asks().getFirst().price()).isEqualByComparingTo("97010");
        assertThat(quotes).hasSize(1);
        assertThat(trades).singleElement().satisfies(t -> assertThat(t.price()).isEqualByComparingTo("97005"));
        assertThat(bars).singleElement().satisfies(bar -> {
            assertThat(bar.high()).isEqualByComparingTo("97012.5");
            // Moved by whole minutes to "now": still at a full minute, no longer in the recorded past.
            assertThat(bar.time().truncatedTo(ChronoUnit.MINUTES)).isEqualTo(bar.time());
            assertThat(bar.time()).isAfter(Instant.now().minus(Duration.ofMinutes(2)));
        });
        // Prices keep every digit through the replay.
        assertThat(clients.marketData
                        .getBars(BTC.value(), "1Min", null, null, null, null)
                        .bars()
                        .get("BTC/USD"))
                .singleElement()
                .satisfies(bar -> assertThat(bar.vwap()).isEqualByComparingTo("97001.1"));
        assertThat(clients.marketData
                        .getLatestOrderbooks(List.of(BTC))
                        .orderbooks()
                        .get("BTC/USD")
                        .asks())
                .singleElement()
                .satisfies(level -> assertThat(level.size()).isEqualByComparingTo("0.4"));
        awaitReplayFinished(clients);
    }

    private static void awaitReplayFinished(MockClients clients) {
        await().atMost(Duration.ofSeconds(10))
                .untilAsserted(() -> assertThat(clients.admin
                                .get()
                                .uri("/admin/replay")
                                .retrieve()
                                .body(String.class))
                        .contains("\"running\":false")
                        .contains("\"lines_replayed\":3"));
    }

    private static String line(long millis, String message) {
        return "{\"receivedAt\":\"" + RECORDED.plusMillis(millis) + "\",\"message\":" + message + "}";
    }

    private static Path writeRecording() {
        try {
            Path file = Files.createTempFile("alpaca-mock-replay", ".jsonl.gz");
            file.toFile().deleteOnExit();
            try (OutputStream out = new GZIPOutputStream(Files.newOutputStream(file))) {
                for (String l : LINES) {
                    out.write((l + "\n").getBytes(StandardCharsets.UTF_8));
                }
            }
            return file;
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }
}
