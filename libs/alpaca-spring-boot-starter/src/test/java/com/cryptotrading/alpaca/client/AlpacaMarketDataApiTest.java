package com.cryptotrading.alpaca.client;

import static com.github.tomakehurst.wiremock.client.WireMock.aResponse;
import static com.github.tomakehurst.wiremock.client.WireMock.absent;
import static com.github.tomakehurst.wiremock.client.WireMock.equalTo;
import static com.github.tomakehurst.wiremock.client.WireMock.get;
import static com.github.tomakehurst.wiremock.client.WireMock.getRequestedFor;
import static com.github.tomakehurst.wiremock.client.WireMock.okJson;
import static com.github.tomakehurst.wiremock.client.WireMock.urlPathEqualTo;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.cryptotrading.alpaca.error.AlpacaRateLimitedException;
import com.cryptotrading.alpaca.error.AlpacaRejectedException;
import com.cryptotrading.alpaca.error.AlpacaUnavailableException;
import com.cryptotrading.alpaca.model.Symbol;
import com.cryptotrading.alpaca.model.marketdata.Bar;
import com.cryptotrading.alpaca.model.marketdata.BarsPage;
import com.cryptotrading.alpaca.model.marketdata.Orderbook;
import com.cryptotrading.alpaca.model.marketdata.Quote;
import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

class AlpacaMarketDataApiTest extends AlpacaApiTestSupport {

    private static final String BARS = "/v1beta3/crypto/us/bars";
    private static final String ORDERBOOKS = "/v1beta3/crypto/us/latest/orderbooks";
    private static final String QUOTES = "/v1beta3/crypto/us/latest/quotes";

    private AlpacaMarketDataApi api;

    @BeforeEach
    void createClient() {
        api = AlpacaClientFactory.marketData(properties, observations);
    }

    @Test
    void barsAreReadAsExactDecimals() {
        ALPACA.stubFor(get(urlPathEqualTo(BARS))
                .withQueryParam("symbols", equalTo("BTC/USD"))
                .withQueryParam("timeframe", equalTo("1Min"))
                .withQueryParam("start", equalTo("2022-05-27T10:00:00Z"))
                .withQueryParam("limit", equalTo("1000"))
                .withQueryParam("sort", equalTo("asc"))
                .withQueryParam("end", absent())
                .withQueryParam("page_token", absent())
                .willReturn(okJson(sample("bars-btc-usd.json"))));

        BarsPage page = api.getBars("BTC/USD", "1Min", Instant.parse("2022-05-27T10:00:00Z"), null, 1000, null);

        Bar bar = page.bars().get("BTC/USD").getFirst();
        assertThat(bar.time()).isEqualTo(Instant.parse("2022-05-27T10:18:00Z"));
        assertThat(bar.open()).isEqualTo(new BigDecimal("28999"));
        assertThat(bar.close()).isEqualTo(new BigDecimal("29003"));
        assertThat(bar.volume()).isEqualTo(new BigDecimal("0.01"));
        assertThat(bar.vwap()).isEqualTo(new BigDecimal("29001"));
        assertThat(bar.tradeCount()).isEqualTo(4);
        assertThat(page.nextPageToken()).isEqualTo("MTY0MDk0ODkyMzAwMDAwMDAwMHwyNDg0MzE3MQ==");
        ALPACA.verify(getRequestedFor(urlPathEqualTo(BARS))
                .withHeader("APCA-API-KEY-ID", equalTo(KEY_ID))
                .withHeader("APCA-API-SECRET-KEY", equalTo(SECRET_KEY)));
        assertThat(recorded("GET /v1beta3/crypto/us/bars", "200")).isEqualTo(1);
    }

    @Test
    void invalidBarsRequestIsRejected() {
        ALPACA.stubFor(get(urlPathEqualTo(BARS))
                .willReturn(aResponse().withStatus(400).withBody("{\"message\": \"invalid timeframe\"}")));

        assertThatThrownBy(() -> api.getBars("BTC/USD", "7Fortnights", null, null, null, null))
                .isInstanceOf(AlpacaRejectedException.class)
                .hasMessage("Alpaca rejected GET /v1beta3/crypto/us/bars: HTTP 400, invalid timeframe");
    }

    @Test
    void latestOrderbooksForSeveralSymbols() {
        ALPACA.stubFor(get(urlPathEqualTo(ORDERBOOKS))
                .withQueryParam("symbols", equalTo("BTC/USD,ETH/USD"))
                .willReturn(okJson(sample("orderbooks-btc-usd.json"))));

        Orderbook book = api.getLatestOrderbooks(List.of(Symbol.parse("BTC/USD"), Symbol.parse("ETH/USD")))
                .orderbooks()
                .get("BTC/USD");

        assertThat(book.time()).isEqualTo(Instant.parse("2022-06-24T08:00:14.137774336Z"));
        assertThat(book.asks().getFirst().price()).isEqualTo(new BigDecimal("21022.5"));
        assertThat(book.asks().get(1).size()).isEqualTo(new BigDecimal("0"));
        assertThat(book.bids().get(1).size()).isEqualTo(new BigDecimal("3E-7"));
    }

    @Test
    void forbiddenMarketDataIsRejected() {
        ALPACA.stubFor(get(urlPathEqualTo(ORDERBOOKS))
                .willReturn(aResponse().withStatus(403).withBody("{\"message\": \"forbidden\"}")));

        assertThatThrownBy(() -> api.getLatestOrderbooks("BTC/USD"))
                .isInstanceOf(AlpacaRejectedException.class)
                .hasMessageContaining("HTTP 403");
    }

    @Test
    void latestQuotes() {
        ALPACA.stubFor(get(urlPathEqualTo(QUOTES))
                .withQueryParam("symbols", equalTo("BTC/USD,ETH/USD"))
                .willReturn(okJson(sample("quotes.json"))));

        Quote quote = api.getLatestQuotes("BTC/USD,ETH/USD").quotes().get("BTC/USD");

        assertThat(quote.bidPrice()).isEqualTo(new BigDecimal("97002.1"));
        assertThat(quote.bidSize()).isEqualTo(new BigDecimal("0.8132"));
        assertThat(quote.askPrice()).isEqualTo(new BigDecimal("97010.5"));
        assertThat(quote.askSize()).isEqualTo(new BigDecimal("0.42"));
        assertThat(quote.time()).isEqualTo(Instant.parse("2026-12-01T09:30:00.123456789Z"));
        assertThat(recorded("GET /v1beta3/crypto/us/latest/quotes", "200")).isEqualTo(1);
    }

    @Test
    void rateLimitedQuotes() {
        ALPACA.stubFor(get(urlPathEqualTo(QUOTES))
                .willReturn(aResponse()
                        .withStatus(429)
                        .withHeader("X-RateLimit-Limit", "200")
                        .withHeader("X-RateLimit-Remaining", "0")
                        .withBody("{\"message\": \"too many requests\"}")));

        assertThatThrownBy(() -> api.getLatestQuotes("BTC/USD")).isInstanceOf(AlpacaRateLimitedException.class);
        assertThat(recorded("GET /v1beta3/crypto/us/latest/quotes", "429")).isEqualTo(1);
    }

    @Test
    void rateLimitedMarketDataAlsoFreezesTheGlobalBucket() {
        CountingRateLimiter limiter = new CountingRateLimiter(false);
        AlpacaMarketDataApi limited = AlpacaClientFactory.marketData(properties, observations, limiter);
        ALPACA.stubFor(get(urlPathEqualTo(QUOTES)).willReturn(aResponse().withStatus(429)));

        assertThatThrownBy(() -> limited.getLatestQuotes("BTC/USD")).isInstanceOf(AlpacaRateLimitedException.class);
        assertThat(limiter.rateLimited).hasValue(1);
    }

    @Test
    void slowMarketDataIsUnavailable() {
        ALPACA.stubFor(get(urlPathEqualTo(QUOTES))
                .willReturn(okJson(sample("quotes.json")).withFixedDelay(2_000)));
        properties.getTimeouts().setQuery(SHORT_TIMEOUT);
        AlpacaMarketDataApi api = AlpacaClientFactory.marketData(properties, observations);

        assertThatThrownBy(() -> api.getLatestQuotes("BTC/USD")).isInstanceOf(AlpacaUnavailableException.class);
    }
}
