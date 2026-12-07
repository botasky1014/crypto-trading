package com.cryptotrading.alpaca.client;

import static com.github.tomakehurst.wiremock.core.WireMockConfiguration.wireMockConfig;

import com.cryptotrading.alpaca.config.AlpacaProperties;
import com.github.tomakehurst.wiremock.junit5.WireMockExtension;
import io.micrometer.core.instrument.Timer;
import io.micrometer.core.instrument.observation.DefaultMeterObservationHandler;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import io.micrometer.observation.ObservationRegistry;
import java.io.IOException;
import java.io.InputStream;
import java.io.UncheckedIOException;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.extension.RegisterExtension;

/** WireMock stands in for Alpaca; responses come from {@code src/test/resources/alpaca-samples}. */
abstract class AlpacaApiTestSupport {

    static final String KEY_ID = "PKWIREMOCKKEYID000001";
    static final String SECRET_KEY = "wiremock-secret-must-never-leak";

    /** Timeout for tests that expect a slow response to time out (their responses are delayed by seconds). */
    static final Duration SHORT_TIMEOUT = Duration.ofMillis(300);

    @RegisterExtension
    static final WireMockExtension ALPACA = WireMockExtension.newInstance()
            .options(wireMockConfig().dynamicPort())
            .build();

    final SimpleMeterRegistry meters = new SimpleMeterRegistry();
    final ObservationRegistry observations = ObservationRegistry.create();
    final AlpacaProperties properties = new AlpacaProperties();

    @BeforeEach
    void setUpAlpacaProperties() {
        observations.observationConfig().observationHandler(new DefaultMeterObservationHandler(meters));
        URI base = URI.create(ALPACA.baseUrl());
        properties.setKeyId(KEY_ID);
        properties.setSecretKey(SECRET_KEY);
        properties.setTradingUrl(base);
        properties.setDataUrl(base);
        properties.setTradeUpdatesStreamUrl(URI.create("ws://localhost:" + base.getPort() + "/stream"));
        properties.setMarketDataStreamUrl(URI.create("ws://localhost:" + base.getPort() + "/v1beta3/crypto/us"));
        // Generous: a busy build machine (cold JVM and WireMock) must not turn a normal response into a timeout.
        // Tests of the timeouts themselves set SHORT_TIMEOUT and create their own client.
        properties.getTimeouts().setOrder(Duration.ofSeconds(5));
        properties.getTimeouts().setQuery(Duration.ofSeconds(5));
        // One attempt: these tests check single responses; retries are covered by AlpacaResilienceTest.
        properties.getResilience().getRetry().setMaxAttempts(1);
    }

    static String sample(String name) {
        try (InputStream in = AlpacaApiTestSupport.class.getResourceAsStream("/alpaca-samples/" + name)) {
            if (in == null) {
                throw new IllegalArgumentException("No sample " + name);
            }
            return new String(in.readAllBytes(), StandardCharsets.UTF_8);
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    long recorded(String endpoint, String status) {
        Timer timer = meters.find("alpaca.http.requests")
                .tag("endpoint", endpoint)
                .tag("status", status)
                .timer();
        return timer == null ? 0 : timer.count();
    }
}
