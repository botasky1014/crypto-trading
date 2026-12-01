package com.cryptotrading.alpaca.config;

import static org.assertj.core.api.Assertions.assertThat;

import com.cryptotrading.alpaca.client.AlpacaMarketDataApi;
import com.cryptotrading.alpaca.client.AlpacaTradingApi;
import java.time.Duration;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.boot.autoconfigure.AutoConfigurations;
import org.springframework.boot.diagnostics.FailureAnalysis;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;

@ExtendWith(OutputCaptureExtension.class)
class AlpacaAutoConfigurationTest {

    private static final String KEY_ID = "PKTESTKEYID0000000001";
    private static final String SECRET_KEY = "test-secret-key-must-never-be-logged";

    private final ApplicationContextRunner runner = new ApplicationContextRunner()
            .withConfiguration(AutoConfigurations.of(AlpacaAutoConfiguration.class))
            .withPropertyValues("alpaca.key-id=" + KEY_ID, "alpaca.secret-key=" + SECRET_KEY);

    @Test
    void defaultsPointToPaperTradingAndMarketData() {
        runner.run(context -> {
            assertThat(context)
                    .hasNotFailed()
                    .hasSingleBean(AlpacaLiveGuard.class)
                    .hasSingleBean(AlpacaTradingApi.class)
                    .hasSingleBean(AlpacaMarketDataApi.class);
            AlpacaProperties properties = context.getBean(AlpacaProperties.class);
            assertThat(properties.getTradingUrl()).hasToString("https://paper-api.alpaca.markets");
            assertThat(properties.getDataUrl()).hasToString("https://data.alpaca.markets");
            assertThat(properties.getMarketDataStreamUrl())
                    .hasToString("wss://stream.data.alpaca.markets/v1beta3/crypto/us");
            assertThat(properties.getTradeUpdatesStreamUrl()).hasToString("wss://paper-api.alpaca.markets/stream");
            assertThat(properties.getTimeouts().getQuery()).isEqualTo(Duration.ofSeconds(3));
            assertThat(properties.getTimeouts().getOrder()).isEqualTo(Duration.ofSeconds(5));
            assertThat(properties.getRateLimit().getGlobalCapacity()).isEqualTo(180);
            assertThat(properties.getRateLimit().getUserCapacity()).isEqualTo(20);
            assertThat(properties.getRateLimit().getRefillPeriod()).isEqualTo(Duration.ofMinutes(1));
            assertThat(properties.getRateLimit().getSystemQueryMinRemainingPercent())
                    .isEqualTo(30);
            assertThat(properties.getRateLimit().getBackgroundMinRemainingPercent())
                    .isEqualTo(50);
            assertThat(properties.getRateLimit().getFreezeAfterRateLimited()).isEqualTo(Duration.ofSeconds(10));
            AlpacaProperties.Resilience resilience = properties.getResilience();
            assertThat(resilience.getRetry().getMaxAttempts()).isEqualTo(3);
            assertThat(resilience.getRetry().getInitialInterval()).isEqualTo(Duration.ofMillis(200));
            assertThat(resilience.getRetry().getMultiplier()).isEqualTo(2);
            assertThat(resilience.getCircuitBreaker().getFailureRatePercent()).isEqualTo(50);
            assertThat(resilience.getCircuitBreaker().getMinimumNumberOfCalls()).isEqualTo(20);
            assertThat(resilience.getCircuitBreaker().getWaitInOpenState()).isEqualTo(Duration.ofSeconds(30));
            assertThat(properties.getKeyId()).isEqualTo(KEY_ID);
            assertThat(properties.getSecretKey()).isEqualTo(SECRET_KEY);
        });
    }

    @ParameterizedTest
    @CsvSource({
        // live trading REST and trade updates stream
        "alpaca.trading-url, https://api.alpaca.markets",
        "alpaca.trade-updates-stream-url, wss://api.alpaca.markets/stream",
        "alpaca.trading-url, https://API.Alpaca.Markets.",
        // other Alpaca products, or a market data host used for trading
        "alpaca.trading-url, https://broker-api.alpaca.markets",
        "alpaca.trading-url, https://data.alpaca.markets",
        "alpaca.data-url, https://api.alpaca.markets",
        "alpaca.market-data-stream-url, wss://paper-api.alpaca.markets/stream",
        // unknown hosts and look-alikes
        "alpaca.trading-url, https://paper-api.alpaca.markets.example.com",
        "alpaca.data-url, https://proxy.example.com",
        // plain text to Alpaca, credentials in the URL
        "alpaca.trading-url, http://paper-api.alpaca.markets",
        "alpaca.market-data-stream-url, ws://stream.data.alpaca.markets/v1beta3/crypto/us",
        "alpaca.trading-url, https://user:pass@paper-api.alpaca.markets"
    })
    void anythingButPaperTradingOrMarketDataFailsTheStartup(String property, String url) {
        runner.withPropertyValues(property + "=" + url).run(context -> {
            assertThat(context).hasFailed();
            assertThat(context.getStartupFailure())
                    .rootCause()
                    .isInstanceOf(AlpacaLiveEndpointException.class)
                    .hasMessageContaining(property)
                    .hasMessageNotContaining(SECRET_KEY);
        });
    }

    @Test
    void liveHostCannotBeWhitelistedAsMock() {
        runner.withPropertyValues(
                        "alpaca.mock-hosts=localhost,api.alpaca.markets",
                        "alpaca.trading-url=https://api.alpaca.markets")
                .run(context -> assertThat(context.getStartupFailure())
                        .rootCause()
                        .isInstanceOf(AlpacaLiveEndpointException.class)
                        .hasMessageContaining("api.alpaca.markets"));
    }

    @ParameterizedTest
    @ValueSource(strings = {"localhost", "127.0.0.1", "[::1]", "alpaca-mock"})
    void alpacaMockIsAllowed(String host) {
        runner.withPropertyValues(
                        "alpaca.trading-url=http://" + host + ":8099",
                        "alpaca.data-url=http://" + host + ":8099",
                        "alpaca.trade-updates-stream-url=ws://" + host + ":8098/stream",
                        "alpaca.market-data-stream-url=ws://" + host + ":8098/v1beta3/crypto/us")
                .run(context -> assertThat(context).hasNotFailed());
    }

    @Test
    void missingCredentialsFailTheStartup() {
        new ApplicationContextRunner()
                .withConfiguration(AutoConfigurations.of(AlpacaAutoConfiguration.class))
                .run(context -> assertThat(context.getStartupFailure())
                        .rootCause()
                        .isInstanceOf(AlpacaLiveEndpointException.class)
                        .hasMessageContaining("alpaca.key-id is not set")
                        .hasMessageContaining("alpaca.secret-key is not set"));
    }

    @Test
    void failureAnalysisExplainsTheFix() {
        runner.withPropertyValues("alpaca.trading-url=https://api.alpaca.markets")
                .run(context -> {
                    FailureAnalysis analysis =
                            new AlpacaLiveGuardFailureAnalyzer().analyze(context.getStartupFailure());
                    assertThat(analysis).isNotNull();
                    assertThat(analysis.getDescription()).contains("alpaca.trading-url points to api.alpaca.markets");
                    assertThat(analysis.getAction()).contains("never connects to a live Alpaca account");
                });
    }

    @Test
    void credentialsNeverAppearInLogsOrToString(CapturedOutput output) {
        runner.withPropertyValues("logging.level.org.springframework=DEBUG", "logging.level.com.cryptotrading=TRACE")
                .run(context -> {
                    AlpacaProperties properties = context.getBean(AlpacaProperties.class);
                    assertThat(properties.toString())
                            .doesNotContain(SECRET_KEY)
                            .doesNotContain(KEY_ID)
                            .contains("secretKey=******");
                });
        runner.withPropertyValues("alpaca.trading-url=https://api.alpaca.markets")
                .run(context -> assertThat(context).hasFailed());

        assertThat(output).doesNotContain(SECRET_KEY);
    }
}
