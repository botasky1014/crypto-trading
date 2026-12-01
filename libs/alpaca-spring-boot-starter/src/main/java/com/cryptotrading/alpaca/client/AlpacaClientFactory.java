package com.cryptotrading.alpaca.client;

import com.cryptotrading.alpaca.config.AlpacaLiveGuard;
import com.cryptotrading.alpaca.config.AlpacaProperties;
import com.cryptotrading.alpaca.ratelimit.AlpacaRateLimiter;
import io.github.resilience4j.bulkhead.Bulkhead;
import io.github.resilience4j.bulkhead.BulkheadConfig;
import io.github.resilience4j.bulkhead.BulkheadRegistry;
import io.github.resilience4j.circuitbreaker.CircuitBreaker;
import io.github.resilience4j.circuitbreaker.CircuitBreakerConfig;
import io.github.resilience4j.circuitbreaker.CircuitBreakerRegistry;
import io.github.resilience4j.core.IntervalFunction;
import io.github.resilience4j.micrometer.tagged.TaggedBulkheadMetrics;
import io.github.resilience4j.micrometer.tagged.TaggedCircuitBreakerMetrics;
import io.github.resilience4j.micrometer.tagged.TaggedRetryMetrics;
import io.github.resilience4j.retry.Retry;
import io.github.resilience4j.retry.RetryConfig;
import io.github.resilience4j.retry.RetryRegistry;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.observation.ObservationRegistry;
import java.net.URI;
import java.net.http.HttpClient;
import java.time.Duration;
import java.util.function.Predicate;
import org.jspecify.annotations.Nullable;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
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
 * {@code alpaca.http.requests} metric, exception translation and Resilience4j (bulkhead, retry, circuit
 * breaker; see {@link AlpacaResilienceInterceptor}). Checks the live protection again before building
 * (design.md 8.3).
 *
 * <p>Timeouts: connect {@code alpaca.timeouts.connect}. The trading API has two HTTP clients: placing and
 * canceling orders wait {@code alpaca.timeouts.order} (5 s), everything else {@code alpaca.timeouts.query}
 * (3 s); market data uses {@code query}.
 *
 * <p>Resilience4j instances: circuit breaker and bulkhead {@value #TRADING} and {@value #MARKET_DATA}; retries
 * {@value #TRADING}, {@value #TRADING_ORDER} and {@value #MARKET_DATA}. With a {@link MeterRegistry} their
 * state is exported, e.g. {@code resilience4j_circuitbreaker_state{name="alpaca-trading",state="open"}}.
 */
public final class AlpacaClientFactory {

    public static final String TRADING = "alpaca-trading";
    public static final String TRADING_ORDER = "alpaca-trading-order";
    public static final String MARKET_DATA = "alpaca-market-data";

    private static final Logger log = LoggerFactory.getLogger(AlpacaClientFactory.class);

    private AlpacaClientFactory() {}

    public static AlpacaTradingApi trading(AlpacaProperties properties, ObservationRegistry observationRegistry) {
        return trading(properties, observationRegistry, null, null);
    }

    public static AlpacaTradingApi trading(
            AlpacaProperties properties,
            ObservationRegistry observationRegistry,
            @Nullable AlpacaRateLimiter rateLimiter) {
        return trading(properties, observationRegistry, rateLimiter, null);
    }

    /**
     * Trading client.
     *
     * @param rateLimiter told about every 429, so the global bucket is emptied and frozen (design.md 5.6);
     *     null without a rate limiter
     * @param meterRegistry receives the Resilience4j metrics; null for none
     */
    public static AlpacaTradingApi trading(
            AlpacaProperties properties,
            ObservationRegistry observationRegistry,
            @Nullable AlpacaRateLimiter rateLimiter,
            @Nullable MeterRegistry meterRegistry) {
        AlpacaLiveGuard.check(properties);
        AlpacaProperties.Resilience resilience = properties.getResilience();
        AlpacaTradingApi queries = http(
                restClient(
                        properties,
                        properties.getTradingUrl(),
                        properties.getTimeouts().getQuery(),
                        observationRegistry,
                        rateLimiter),
                AlpacaTradingApi.class,
                "trading");
        AlpacaTradingApi orders = http(
                restClient(
                        properties,
                        properties.getTradingUrl(),
                        properties.getTimeouts().getOrder(),
                        observationRegistry,
                        rateLimiter),
                AlpacaTradingApi.class,
                "trading");
        Registries registries = new Registries(meterRegistry);
        CircuitBreaker circuitBreaker = registries.circuitBreaker(TRADING, resilience.getCircuitBreaker());
        Bulkhead bulkhead = registries.bulkhead(
                TRADING, resilience.getBulkhead().getTradingMaxConcurrentCalls(), resilience.getBulkhead());
        Retry queryRetry =
                registries.retry(TRADING, resilience.getRetry(), AlpacaResilienceInterceptor::retryableQueryFailure);
        Retry orderRetry = registries.retry(
                TRADING_ORDER, resilience.getRetry(), AlpacaResilienceInterceptor::retryableOrderFailure);
        registries.bindMetrics();
        return resilient(
                AlpacaTradingApi.class,
                new AlpacaResilienceInterceptor(queries, orders, bulkhead, circuitBreaker, queryRetry, orderRetry));
    }

    public static AlpacaMarketDataApi marketData(AlpacaProperties properties, ObservationRegistry observationRegistry) {
        return marketData(properties, observationRegistry, null, null);
    }

    public static AlpacaMarketDataApi marketData(
            AlpacaProperties properties,
            ObservationRegistry observationRegistry,
            @Nullable AlpacaRateLimiter rateLimiter) {
        return marketData(properties, observationRegistry, rateLimiter, null);
    }

    /**
     * Market data client, with its own circuit breaker and bulkhead, so its failures never block trading.
     * A 429 also freezes the global bucket: whether market data has its own limit is checked on the paper
     * account in P2-T09 (A3); until then this is the cautious choice.
     */
    public static AlpacaMarketDataApi marketData(
            AlpacaProperties properties,
            ObservationRegistry observationRegistry,
            @Nullable AlpacaRateLimiter rateLimiter,
            @Nullable MeterRegistry meterRegistry) {
        AlpacaLiveGuard.check(properties);
        AlpacaProperties.Resilience resilience = properties.getResilience();
        AlpacaMarketDataApi api = http(
                restClient(
                        properties,
                        properties.getDataUrl(),
                        properties.getTimeouts().getQuery(),
                        observationRegistry,
                        rateLimiter),
                AlpacaMarketDataApi.class,
                "marketData");
        Registries registries = new Registries(meterRegistry);
        CircuitBreaker circuitBreaker = registries.circuitBreaker(MARKET_DATA, resilience.getCircuitBreaker());
        Bulkhead bulkhead = registries.bulkhead(
                MARKET_DATA, resilience.getBulkhead().getMarketDataMaxConcurrentCalls(), resilience.getBulkhead());
        Retry retry = registries.retry(
                MARKET_DATA, resilience.getRetry(), AlpacaResilienceInterceptor::retryableQueryFailure);
        registries.bindMetrics();
        return resilient(
                AlpacaMarketDataApi.class,
                new AlpacaResilienceInterceptor(api, api, bulkhead, circuitBreaker, retry, retry));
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

    /** HTTP Interface proxy that only throws Alpaca exceptions. */
    private static <T> T http(RestClient client, Class<T> type, String api) {
        T httpService = HttpServiceProxyFactory.builderFor(RestClientAdapter.create(client))
                .build()
                .createClient(type);
        ProxyFactory proxy = new ProxyFactory(httpService);
        proxy.addInterface(type);
        proxy.addAdvice(new AlpacaExceptionTranslator(api));
        return type.cast(proxy.getProxy(type.getClassLoader()));
    }

    private static <T> T resilient(Class<T> type, AlpacaResilienceInterceptor interceptor) {
        ProxyFactory proxy = new ProxyFactory();
        proxy.addInterface(type);
        proxy.addAdvice(interceptor);
        return type.cast(proxy.getProxy(type.getClassLoader()));
    }

    /** The Resilience4j instances of one client, exported to Micrometer when a registry is given. */
    private static final class Registries {

        private final @Nullable MeterRegistry meterRegistry;
        private final CircuitBreakerRegistry circuitBreakers = CircuitBreakerRegistry.ofDefaults();
        private final BulkheadRegistry bulkheads = BulkheadRegistry.ofDefaults();
        private final RetryRegistry retries = RetryRegistry.ofDefaults();

        Registries(@Nullable MeterRegistry meterRegistry) {
            this.meterRegistry = meterRegistry;
        }

        CircuitBreaker circuitBreaker(String name, AlpacaProperties.Resilience.CircuitBreaker settings) {
            CircuitBreakerConfig config = CircuitBreakerConfig.custom()
                    .slidingWindowType(CircuitBreakerConfig.SlidingWindowType.COUNT_BASED)
                    .slidingWindowSize(settings.getSlidingWindowSize())
                    .minimumNumberOfCalls(settings.getMinimumNumberOfCalls())
                    .failureRateThreshold(settings.getFailureRatePercent())
                    .waitDurationInOpenState(settings.getWaitInOpenState())
                    .permittedNumberOfCallsInHalfOpenState(settings.getPermittedCallsInHalfOpenState())
                    // Only unavailability is a failure; 4xx and 429 mean that Alpaca is up.
                    .recordException(AlpacaResilienceInterceptor::recordedAsFailure)
                    .build();
            CircuitBreaker circuitBreaker = circuitBreakers.circuitBreaker(name, config);
            circuitBreaker
                    .getEventPublisher()
                    .onStateTransition(event -> log.warn(
                            "Alpaca circuit breaker {}: {}",
                            name,
                            event.getStateTransition().name()));
            return circuitBreaker;
        }

        Bulkhead bulkhead(String name, int maxConcurrentCalls, AlpacaProperties.Resilience.Bulkhead settings) {
            return bulkheads.bulkhead(
                    name,
                    BulkheadConfig.custom()
                            .maxConcurrentCalls(maxConcurrentCalls)
                            .maxWaitDuration(settings.getMaxWait())
                            .build());
        }

        Retry retry(String name, AlpacaProperties.Resilience.Retry settings, Predicate<Throwable> retryable) {
            RetryConfig config = RetryConfig.custom()
                    .maxAttempts(settings.getMaxAttempts())
                    .intervalFunction(IntervalFunction.ofExponentialRandomBackoff(
                            settings.getInitialInterval(),
                            settings.getMultiplier(),
                            settings.getRandomizationPercent() / 100.0))
                    .retryOnException(retryable)
                    .build();
            Retry retry = retries.retry(name, config);
            retry.getEventPublisher()
                    .onRetry(event -> log.warn(
                            "Retrying Alpaca call ({}) in {} after attempt {}: {}",
                            name,
                            event.getWaitInterval(),
                            event.getNumberOfRetryAttempts(),
                            String.valueOf(event.getLastThrowable())));
            return retry;
        }

        void bindMetrics() {
            MeterRegistry registry = meterRegistry;
            if (registry == null) {
                return;
            }
            TaggedCircuitBreakerMetrics.ofCircuitBreakerRegistry(circuitBreakers)
                    .bindTo(registry);
            TaggedBulkheadMetrics.ofBulkheadRegistry(bulkheads).bindTo(registry);
            TaggedRetryMetrics.ofRetryRegistry(retries).bindTo(registry);
        }
    }
}
