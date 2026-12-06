package com.cryptotrading.alpacamock;

import com.cryptotrading.alpaca.client.AlpacaClientFactory;
import com.cryptotrading.alpaca.client.AlpacaMarketDataApi;
import com.cryptotrading.alpaca.client.AlpacaTradingApi;
import com.cryptotrading.alpaca.config.AlpacaProperties;
import com.cryptotrading.alpaca.stream.MarketDataStream;
import com.cryptotrading.alpaca.stream.TradeUpdatesStream;
import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import io.micrometer.observation.ObservationRegistry;
import java.net.URI;
import java.time.Duration;
import org.springframework.http.MediaType;
import org.springframework.web.client.RestClient;

/** The starter's real clients, pointed at a mock running on {@code port} (key from mock-test.properties). */
final class MockClients {

    static final String KEY_ID = "PKMOCKTESTKEY0000001";
    static final String SECRET_KEY = "mock-test-secret-never-logged";

    final AlpacaProperties properties = new AlpacaProperties();
    final SimpleMeterRegistry meters = new SimpleMeterRegistry();
    final AlpacaTradingApi trading;
    final AlpacaMarketDataApi marketData;
    final RestClient admin;

    MockClients(int port) {
        URI http = URI.create("http://localhost:" + port);
        properties.setKeyId(KEY_ID);
        properties.setSecretKey(SECRET_KEY);
        properties.setTradingUrl(http);
        properties.setDataUrl(http);
        properties.setMarketDataStreamUrl(URI.create("ws://localhost:" + port + "/v1beta3/crypto/us"));
        properties.setTradeUpdatesStreamUrl(URI.create("ws://localhost:" + port + "/stream"));
        // One attempt: the fault tests look at single responses.
        properties.getResilience().getRetry().setMaxAttempts(1);
        AlpacaProperties.Streams streams = properties.getStreams();
        streams.setInitialBackoff(Duration.ofMillis(200));
        streams.setMaxBackoff(Duration.ofSeconds(1));
        trading = AlpacaClientFactory.trading(properties, ObservationRegistry.NOOP);
        marketData = AlpacaClientFactory.marketData(properties, ObservationRegistry.NOOP);
        admin = RestClient.builder()
                .baseUrl(http.toString())
                .defaultHeaders(h -> h.setContentType(MediaType.APPLICATION_JSON))
                .build();
    }

    MarketDataStream marketDataStream() {
        return new MarketDataStream(properties, meters);
    }

    TradeUpdatesStream tradeUpdatesStream() {
        return new TradeUpdatesStream(properties, meters);
    }

    void post(String path, String json) {
        admin.post().uri(path).body(json).retrieve().toBodilessEntity();
    }

    void reset() {
        admin.post().uri("/admin/reset").retrieve().toBodilessEntity();
    }

    void book(String symbol, String bids, String asks) {
        post("/admin/orderbooks", "{\"symbol\":\"" + symbol + "\",\"bids\":" + bids + ",\"asks\":" + asks + "}");
    }

    double reconnects(String stream) {
        return meters.find("md.ws.reconnect").tag("stream", stream).counters().stream()
                .mapToDouble(Counter::count)
                .sum();
    }
}
