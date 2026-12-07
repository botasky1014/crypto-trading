package com.cryptotrading.alpaca.stream;

import com.cryptotrading.alpaca.config.AlpacaProperties;
import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import java.net.URI;
import java.time.Duration;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;

/** A fake Alpaca stream server per test; short timings so reconnects happen within a second. */
abstract class StreamTestSupport {

    /**
     * Upper limit of every wait: only reached when something is wrong, since a wait ends as soon as its condition
     * holds. Generous because a busy build machine (swapping, many test JVMs) can stall a thread for seconds.
     */
    static final Duration AWAIT = Duration.ofSeconds(30);

    FakeAlpacaStreamServer server;
    final AlpacaProperties properties = new AlpacaProperties();
    final SimpleMeterRegistry meters = new SimpleMeterRegistry();

    @BeforeEach
    void startServer() throws Exception {
        server = new FakeAlpacaStreamServer();
        properties.setKeyId(FakeAlpacaStreamServer.KEY_ID);
        properties.setSecretKey(FakeAlpacaStreamServer.SECRET_KEY);
        properties.setMarketDataStreamUrl(server.marketDataUri());
        properties.setTradeUpdatesStreamUrl(server.tradeUpdatesUri());
        properties.setTradingUrl(URI.create("http://localhost:8099"));
        properties.setDataUrl(URI.create("http://localhost:8099"));
        AlpacaProperties.Streams streams = properties.getStreams();
        streams.setInitialBackoff(Duration.ofMillis(200));
        streams.setMaxBackoff(Duration.ofSeconds(2));
        streams.setIdleTimeout(Duration.ofSeconds(5));
        streams.setPingInterval(Duration.ofSeconds(1));
    }

    @AfterEach
    void stopServer() throws Exception {
        server.close();
    }

    double reconnects(String stream, String reason) {
        Counter counter = meters.find("md.ws.reconnect")
                .tag("stream", stream)
                .tag("reason", reason)
                .counter();
        return counter == null ? 0 : counter.count();
    }

    double messages(String stream, String type) {
        Counter counter = meters.find("md.ws.messages")
                .tag("stream", stream)
                .tag("type", type)
                .counter();
        return counter == null ? 0 : counter.count();
    }
}
