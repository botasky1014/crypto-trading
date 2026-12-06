package com.cryptotrading.alpacaprobe;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.awaitility.Awaitility.await;

import com.cryptotrading.alpaca.error.AlpacaNotFoundException;
import com.cryptotrading.alpacaprobe.controller.ProbeCommands;
import java.io.ByteArrayInputStream;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.zip.GZIPInputStream;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.builder.SpringApplicationBuilder;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.springframework.context.ConfigurableApplicationContext;

/** Every command of the probe against a real alpaca-mock (the plan's verification, automated). */
@ExtendWith(OutputCaptureExtension.class)
class ProbeAgainstMockTest {

    private static MockServer mock;
    private static ConfigurableApplicationContext probe;
    private static ProbeCommands commands;

    @BeforeAll
    static void start() {
        mock = new MockServer();
        probe = new SpringApplicationBuilder(AlpacaProbeApplication.class).run(mock.probeArgs());
        commands = probe.getBean(ProbeCommands.class);
    }

    @AfterAll
    static void stop() {
        probe.close();
        mock.close();
    }

    @BeforeEach
    void reset() {
        mock.post("/admin/reset", "");
        mock.post(
                "/admin/orderbooks",
                "{\"symbol\":\"BTC/USD\",\"bids\":[{\"p\":97000,\"s\":0.5}],"
                        + "\"asks\":[{\"p\":97010,\"s\":0.05},{\"p\":97020,\"s\":1}]}");
    }

    @Test
    void readCommands() {
        assertThat(commands.target()).startsWith("mock (trading http://localhost:" + mock.port);
        assertThat(commands.account()).contains("cash                100000").contains("status              ACTIVE");
        assertThat(commands.assets(List.of("BTC/USD", "ETH-USD")))
                .contains("BTC/USD    active   true      0.000022899  0.000000001")
                .contains("ETH/USD");
        assertThat(commands.assets(null).lines()).hasSize(6);
        assertThat(commands.quote("btc/usd"))
                .isEqualTo(commands.quote("BTC/USD"))
                .contains("bid 97000 x 0.5");
        assertThat(commands.book("BTC/USD", 1))
                .contains("97000 x 0.5              | 97010 x 0.05")
                .doesNotContain("97020")
                .endsWith("levels: 1 bids, 2 asks");
        assertThat(commands.quote("SOL/USD")).isEqualTo("No quote for SOL/USD");
        assertThat(commands.positions()).contains("BTCUSD").contains("ETHUSD");
        assertThat(commands.ordersOpen()).isEqualTo("No open orders");
        assertThat(commands.activities("cfee", null)).isEqualTo("No CFEE activities");
    }

    @Test
    void ordersNeedYesAndThenShowUpEverywhere() {
        TestContexts declined = new TestContexts();
        assertThat(commands.orderLimit("BTC/USD", "buy", "0.2", "97010", "gtc", declined.answering("y")))
                .isEqualTo("Not sent.");
        assertThat(declined.text())
                .contains("Target   mock")
                .contains("Order    limit buy 0.2 BTC/USD @ 97010 gtc")
                .contains("client_order_id probe-");
        assertThat(commands.ordersOpen()).isEqualTo("No open orders");

        // Only 0.05 at 97010: partially filled, the rest rests.
        TestContexts accepted = new TestContexts();
        String sent = commands.orderLimit("BTC/USD", "buy", "0.2", "97010", "gtc", accepted.answering("yes"));
        assertThat(sent).startsWith("Sent.").contains("status            pending_new");
        String clientOrderId = clientOrderId(sent);
        assertThat(commands.orderGet(clientOrderId))
                .contains("status            partially_filled")
                .contains("filled            0.05 @ avg 97010");
        String open = commands.ordersOpen();
        assertThat(open).contains("partially_filled").contains(clientOrderId);

        assertThat(commands.orderCancel(open.substring(0, 36))).startsWith("Cancel request accepted");
        assertThat(commands.orderGet(clientOrderId)).contains("status            canceled");

        assertThat(commands.orderMarket("BTC/USD", "buy", null, "500", "gtc", new TestContexts().answering("yes")))
                .contains("status            pending_new")
                .contains("qty / notional    - / 500");
        assertThat(commands.activities("CFEE", null).lines()).hasSize(2);
        assertThat(commands.activities("FILL", null)).contains("price 97020").contains("price 97010");
        assertThatThrownBy(() -> commands.orderGet("probe-unknown")).isInstanceOf(AlpacaNotFoundException.class);
    }

    @Test
    void invalidInputIsRejectedBeforeAnythingIsSent() {
        TestContexts context = new TestContexts();
        assertThatThrownBy(() -> commands.orderLimit("BTC/USD", "hold", "1", "1", "gtc", context.answering("yes")))
                .hasMessage("side is buy or sell, got 'hold'");
        assertThatThrownBy(() -> commands.orderLimit("BTC/USD", "buy", "-1", "1", "gtc", context.answering("yes")))
                .hasMessage("qty must be > 0, got -1");
        assertThatThrownBy(() -> commands.orderLimit("BTC/USD", "buy", "1", "1", "day", context.answering("yes")))
                .hasMessage("time in force is gtc or ioc, got 'day'");
        assertThatThrownBy(() -> commands.orderMarket("BTC/USD", "buy", "1", "100", "gtc", context.answering("yes")))
                .hasMessage("Give exactly one of --qty and --notional");
        assertThatThrownBy(() -> commands.quote("BTCUSD")).hasMessage("A pair looks like BTC/USD, got 'BTCUSD'");
        assertThatThrownBy(() -> commands.orderCancel("abc")).hasMessageContaining("is a UUID");
        assertThatThrownBy(() -> commands.streamTrades("0", context.answering("")))
                .hasMessage("seconds must be > 0 and at most 2 hours");
        assertThat(context.text()).isEmpty();
        assertThat(commands.ordersOpen()).isEqualTo("No open orders");
    }

    @Test
    void streamsPrintWhatArrives() throws Exception {
        TestContexts trades = new TestContexts();
        CompletableFuture<String> tradeSummary = CompletableFuture.supplyAsync(() -> {
            try {
                return commands.streamTrades("4", trades.withoutInput());
            } catch (InterruptedException e) {
                throw new IllegalStateException(e);
            }
        });
        TestContexts market = new TestContexts();
        CompletableFuture<String> marketSummary = CompletableFuture.supplyAsync(() -> {
            try {
                return commands.streamMarket("BTC/USD", "4", market.withoutInput());
            } catch (InterruptedException e) {
                throw new IllegalStateException(e);
            }
        });
        // Once both are listening: a fill and a book change.
        await().atMost(Duration.ofSeconds(3)).until(() -> market.text().contains("snapshot"));
        Thread.sleep(300);
        commands.orderLimit("BTC/USD", "buy", "0.01", "97010", "ioc", new TestContexts().answering("yes"));
        mock.post(
                "/admin/orderbooks",
                "{\"symbol\":\"BTC/USD\",\"bids\":[{\"p\":97001,\"s\":2}],\"asks\":[{\"p\":97002,\"s\":3}]}");

        assertThat(tradeSummary.get())
                .contains("trade updates: connected")
                .contains("messages: pending_new 1, new 1, fill 1");
        assertThat(trades.text()).contains("update fill probe-").contains("0.01 @ 97010, position 0.509975");
        assertThat(marketSummary.get())
                .contains("market data: connected")
                .contains("messages: book snapshot 2, quote 1");
        assertThat(market.text())
                .contains("book   BTC/USD snapshot 1 bids 2 asks best bid 97000 x 0.5")
                .contains("quote  BTC/USD bid 97001 x 2 / ask 97002 x 3");
    }

    @Test
    void recordWritesAReplayFile(@TempDir Path dir) throws Exception {
        Path file = dir.resolve("sub/rec.jsonl.gz");
        CompletableFuture<String> summary = CompletableFuture.supplyAsync(() -> {
            try {
                return commands.recordFor(
                        "BTC/USD", Duration.ofSeconds(3), file.toString(), new TestContexts().withoutInput());
            } catch (Exception e) {
                throw new IllegalStateException(e);
            }
        });
        await().atMost(Duration.ofSeconds(3)).until(() -> Files.exists(file));
        Thread.sleep(1000);
        mock.post(
                "/admin/orderbooks",
                "{\"symbol\":\"BTC/USD\",\"bids\":[{\"p\":97001,\"s\":2}],\"asks\":[{\"p\":97002,\"s\":3}]}");

        assertThat(summary.get()).contains("recording: connected").contains("book snapshot 2");
        List<String> lines;
        try (InputStream in = new GZIPInputStream(Files.newInputStream(file))) {
            lines = new String(in.readAllBytes(), StandardCharsets.UTF_8)
                    .lines()
                    .toList();
        }
        assertThat(lines).allMatch(l -> l.startsWith("{\"receivedAt\":\""));
        assertThat(lines.getFirst()).contains("\"msg\":\"connected\"");
        assertThat(lines.getLast()).contains("\"T\":\"q\"").contains("\"bp\":97001");
        assertThatThrownBy(() -> commands.record("BTC/USD", "1", file.toString(), new TestContexts().withoutInput()))
                .hasMessageEndingWith("exists already; choose another file");
    }

    @Test
    void oneCommandRunsAndExitsWithItsStatus(CapturedOutput output) {
        assertThat(runOnce("account")).isZero();
        assertThat(output.getOut()).contains("cash                100000");

        assertThat(runOnce("order-get", "probe-unknown")).isEqualTo(1);
        assertThat(output.getErr()).contains("Error: Unable to execute command order-get: Alpaca rejected GET");

        assertThat(runOnce("no-such-command")).isEqualTo(1);
        assertThat(output.getErr()).contains("Unknown command 'no-such-command'");
    }

    @Test
    void oneOrderCommandReadsTheConfirmationFromStandardInput(CapturedOutput output) {
        InputStream original = System.in;
        try {
            System.setIn(new ByteArrayInputStream("yes\n".getBytes(StandardCharsets.UTF_8)));
            assertThat(runOnce("order-limit", "BTC/USD", "buy", "0.001", "90000", "gtc"))
                    .isZero();
        } finally {
            System.setIn(original);
        }
        assertThat(output.getOut()).contains("Type 'yes' to send the order").contains("Sent.");
        assertThat(commands.ordersOpen()).contains("limit 90000");
    }

    private static int runOnce(String... command) {
        ConfigurableApplicationContext context =
                new SpringApplicationBuilder(AlpacaProbeApplication.class).run(mock.probeArgs(command));
        return SpringApplication.exit(context);
    }

    private static String clientOrderId(String orderText) {
        return orderText
                .lines()
                .filter(l -> l.startsWith("client_order_id"))
                .findFirst()
                .orElseThrow()
                .substring("client_order_id".length())
                .trim();
    }
}
