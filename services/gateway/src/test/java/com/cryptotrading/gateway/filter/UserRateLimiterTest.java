package com.cryptotrading.gateway.filter;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.cryptotrading.gateway.config.EdgeProperties;
import java.util.List;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.data.redis.RedisConnectionFailureException;
import org.springframework.data.redis.core.ReactiveStringRedisTemplate;
import org.springframework.data.redis.core.script.RedisScript;
import reactor.core.publisher.Flux;
import reactor.test.StepVerifier;

class UserRateLimiterTest {

    static final String USER_ID = "8d3c5a4e-0b7f-4c1e-9a8b-2f6d1e0c3b4a";

    @SuppressWarnings("unchecked")
    final RedisScript<List<Long>> script = mock(RedisScript.class);

    final ReactiveStringRedisTemplate redis = mock(ReactiveStringRedisTemplate.class);
    final EdgeProperties.RateLimit settings = new EdgeProperties.RateLimit();
    UserRateLimiter limiter;

    @BeforeEach
    void setUp() {
        limiter = new UserRateLimiter(redis, script, settings);
    }

    @Test
    void oneBucketPerUserUnderTheDesignKey() {
        assertThat(UserRateLimiter.keys(USER_ID))
                .containsExactly("gw:rl:{" + USER_ID + "}:tokens", "gw:rl:{" + USER_ID + "}:timestamp");
    }

    @Test
    void allowedRequestReportsRemainingTokens() {
        when(redis.execute(eq(script), anyList(), anyList())).thenReturn(Flux.just(List.of(1L, 39L)));

        StepVerifier.create(limiter.isAllowed("any-route", USER_ID))
                .assertNext(response -> {
                    assertThat(response.isAllowed()).isTrue();
                    assertThat(response.getHeaders())
                            .containsEntry("X-RateLimit-Remaining", "39")
                            .containsEntry("X-RateLimit-Replenish-Rate", "20")
                            .containsEntry("X-RateLimit-Burst-Capacity", "40");
                })
                .verifyComplete();
        // Same keys whatever the route: the bucket is per user.
        verify(redis).execute(script, UserRateLimiter.keys(USER_ID), List.of("20", "40", "", "1"));
    }

    @Test
    void emptyBucketDenies() {
        when(redis.execute(eq(script), anyList(), anyList())).thenReturn(Flux.just(List.of(0L, 0L)));

        StepVerifier.create(limiter.isAllowed("account", USER_ID))
                .assertNext(response -> assertThat(response.isAllowed()).isFalse())
                .verifyComplete();
    }

    @Test
    void currentSettingsAreUsedOnEveryRequest() {
        when(redis.execute(eq(script), anyList(), anyList())).thenReturn(Flux.just(List.of(1L, 4L)));
        settings.setReplenishRate(2);
        settings.setBurstCapacity(5);

        StepVerifier.create(limiter.isAllowed("account", USER_ID))
                .assertNext(
                        response -> assertThat(response.getHeaders()).containsEntry("X-RateLimit-Burst-Capacity", "5"))
                .verifyComplete();
        verify(redis).execute(script, UserRateLimiter.keys(USER_ID), List.of("2", "5", "", "1"));
    }

    @Test
    void redisFailureAllowsTheRequest() {
        when(redis.execute(eq(script), anyList(), anyList()))
                .thenReturn(Flux.error(new RedisConnectionFailureException("down")));

        StepVerifier.create(limiter.isAllowed("account", USER_ID))
                .assertNext(response -> {
                    assertThat(response.isAllowed()).isTrue();
                    assertThat(response.getHeaders()).containsEntry("X-RateLimit-Remaining", "-1");
                })
                .verifyComplete();
    }
}
