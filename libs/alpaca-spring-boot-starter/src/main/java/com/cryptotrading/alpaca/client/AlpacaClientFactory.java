package com.cryptotrading.alpaca.client;

import com.cryptotrading.alpaca.config.AlpacaLiveGuard;
import com.cryptotrading.alpaca.config.AlpacaProperties;
import com.cryptotrading.alpaca.ratelimit.AlpacaRateLimiter;
import io.micrometer.observation.ObservationRegistry;
import java.net.URI;
import java.net.http.HttpClient;
import java.time.Duration;
import org.jspecify.annotations.Nullable;
import org.springframework.aop.framework.ProxyFactory;
import org.springframework.http.client.JdkClientHttpRequestFactory;
import org.springframework.http.converter.json.JacksonJsonHttpMessageConverter;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.support.RestClientAdapter;
import org.springframework.web.service.invoker.HttpServiceProxyFactory;
import tools.jackson.databind.json.JsonMapper;

/**
 * Builds the Alpaca REST clients: Spring HTTP Interface over {@link RestClient} with the JDK
 * {@link HttpClient} (HTTP/1.1, also against alpaca-mock), the key headers, error mapping, the
 * {@code alpaca.http.requests} metric and exception translation. Checks the live protection again before
 * building (design.md 8.3).
 *
 * <p>Timeouts: connect {@code alpaca.timeouts.connect}; read timeout {@code alpaca.timeouts.order} for the
 * Trading API (placing orders may take longer) and {@code alpaca.timeouts.query} for market data. The
 * shorter limit for trading queries comes with Resilience4j (P2-T05).
 */
public final class AlpacaClientFactory {

    private AlpacaClientFactory() {}

    public static AlpacaTradingApi trading(AlpacaProperties properties, ObservationRegistry observationRegistry) {
        return trading(properties, observationRegistry, null);
    }

    /**
     * Trading client that reports every 429 to the rate limiter.
     *
     * @param rateLimiter told about every 429, so the global bucket is emptied and frozen (design.md 5.6);
     *     null without a rate limiter
     */
    public static AlpacaTradingApi trading(
            AlpacaProperties properties,
            ObservationRegistry observationRegistry,
            @Nullable AlpacaRateLimiter rateLimiter) {
        AlpacaLiveGuard.check(properties);
        RestClient client = restClient(
                properties,
                properties.getTradingUrl(),
                properties.getTimeouts().getOrder(),
                observationRegistry,
                rateLimiter);
        return create(client, AlpacaTradingApi.class, "trading");
    }

    public static AlpacaMarketDataApi marketData(AlpacaProperties properties, ObservationRegistry observationRegistry) {
        return marketData(properties, observationRegistry, null);
    }

    /**
     * A 429 of the market data API also freezes the global bucket: whether market data has its own limit is
     * checked on the paper account in P2-T09 (A3); until then this is the cautious choice.
     */
    public static AlpacaMarketDataApi marketData(
            AlpacaProperties properties,
            ObservationRegistry observationRegistry,
            @Nullable AlpacaRateLimiter rateLimiter) {
        AlpacaLiveGuard.check(properties);
        RestClient client = restClient(
                properties,
                properties.getDataUrl(),
                properties.getTimeouts().getQuery(),
                observationRegistry,
                rateLimiter);
        return create(client, AlpacaMarketDataApi.class, "marketData");
    }

    private static RestClient restClient(
            AlpacaProperties properties,
            URI baseUrl,
            Duration readTimeout,
            ObservationRegistry observationRegistry,
            @Nullable AlpacaRateLimiter rateLimiter) {
        HttpClient httpClient = HttpClient.newBuilder()
                .version(HttpClient.Version.HTTP_1_1)
                .connectTimeout(properties.getTimeouts().getConnect())
                .build();
        JdkClientHttpRequestFactory requestFactory = new JdkClientHttpRequestFactory(httpClient);
        requestFactory.setReadTimeout(readTimeout);
        JsonMapper mapper = AlpacaJson.mapper();
        return RestClient.builder()
                .baseUrl(baseUrl)
                .requestFactory(requestFactory)
                .configureMessageConverters(
                        converters -> converters.withJsonConverter(new JacksonJsonHttpMessageConverter(mapper)))
                .requestInterceptor(new AlpacaAuthInterceptor(properties))
                .defaultStatusHandler(status -> status.isError(), new AlpacaErrorHandler(mapper, rateLimiter))
                .observationRegistry(observationRegistry)
                .observationConvention(new AlpacaObservationConvention())
                .build();
    }

    private static <T> T create(RestClient client, Class<T> type, String api) {
        T httpService = HttpServiceProxyFactory.builderFor(RestClientAdapter.create(client))
                .build()
                .createClient(type);
        ProxyFactory proxy = new ProxyFactory(httpService);
        proxy.addInterface(type);
        proxy.addAdvice(new AlpacaExceptionTranslator(api));
        return type.cast(proxy.getProxy(type.getClassLoader()));
    }
}
