package com.cryptotrading.alpaca.config;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;

import com.cryptotrading.alpaca.stream.FakeAlpacaStreamServer;
import com.cryptotrading.alpaca.stream.MarketDataStream;
import com.cryptotrading.alpaca.stream.StreamState;
import com.cryptotrading.alpaca.stream.TradeUpdatesStream;
import java.net.URI;
import java.time.Duration;
import org.junit.jupiter.api.Test;
import org.springframework.boot.autoconfigure.AutoConfigurations;
import org.springframework.boot.health.contributor.Health;
import org.springframework.boot.health.contributor.HealthIndicator;
import org.springframework.boot.health.contributor.Status;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;

class StreamHealthTest {

    @Test
    void streamsAndTheirHealthIndicatorsAreRegisteredButNotStarted() {
        new ApplicationContextRunner()
                .withConfiguration(AutoConfigurations.of(AlpacaAutoConfiguration.class))
                .withPropertyValues("alpaca.key-id=PK", "alpaca.secret-key=secret")
                .run(context -> {
                    assertThat(context).hasSingleBean(MarketDataStream.class).hasSingleBean(TradeUpdatesStream.class);
                    assertThat(context.getBean(MarketDataStream.class).isRunning())
                            .isFalse();
                    HealthIndicator health =
                            context.getBean("alpacaMarketDataStreamHealthIndicator", HealthIndicator.class);
                    assertThat(health.health().getStatus()).isEqualTo(Status.UP);
                    assertThat(health.health().getDetails())
                            .containsEntry("running", false)
                            .containsEntry("state", StreamState.DISCONNECTED);
                    assertThat(context).hasBean("alpacaTradeUpdatesStreamHealthIndicator");
                });
    }

    @Test
    void startedStreamIsDownUntilConnected() throws Exception {
        try (FakeAlpacaStreamServer server = new FakeAlpacaStreamServer()) {
            AlpacaProperties properties = new AlpacaProperties();
            properties.setKeyId(FakeAlpacaStreamServer.KEY_ID);
            properties.setSecretKey(FakeAlpacaStreamServer.SECRET_KEY);
            properties.setMarketDataStreamUrl(URI.create("ws://localhost:1/v1beta3/crypto/us"));
            properties.setTradingUrl(URI.create("http://localhost:8099"));
            properties.setDataUrl(URI.create("http://localhost:8099"));
            properties.setTradeUpdatesStreamUrl(URI.create("ws://localhost:8098/stream"));
            properties.getStreams().setInitialBackoff(Duration.ofMillis(100));

            MarketDataStream unreachable = new MarketDataStream(properties, null);
            unreachable.start();
            await().atMost(Duration.ofSeconds(30)).until(() -> unreachable.lastError() != null);
            Health down = AlpacaAutoConfiguration.StreamHealthConfiguration.health(unreachable);
            unreachable.stop();
            assertThat(down.getStatus()).isEqualTo(Status.DOWN);
            assertThat(down.getDetails()).containsEntry("running", true).containsKey("lastError");

            properties.setMarketDataStreamUrl(server.marketDataUri());
            MarketDataStream connected = new MarketDataStream(properties, null);
            connected.start();
            await().atMost(Duration.ofSeconds(30)).until(() -> connected.state() == StreamState.CONNECTED);
            Health up = AlpacaAutoConfiguration.StreamHealthConfiguration.health(connected);
            connected.stop();
            assertThat(up.getStatus()).isEqualTo(Status.UP);
            assertThat(up.getDetails())
                    .containsEntry("state", StreamState.CONNECTED)
                    .containsKey("connectedSince");
        }
    }
}
