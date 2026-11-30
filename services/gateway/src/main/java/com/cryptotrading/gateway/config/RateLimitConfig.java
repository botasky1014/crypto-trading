package com.cryptotrading.gateway.config;

import com.cryptotrading.gateway.filter.UserKeyResolver;
import com.cryptotrading.gateway.filter.UserRateLimiter;
import java.util.List;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Primary;
import org.springframework.data.redis.core.ReactiveStringRedisTemplate;
import org.springframework.data.redis.core.script.RedisScript;

/**
 * Per-user rate limit for the {@code RequestRateLimiter} route filter. Both beans are primary, so
 * the filter uses them instead of Spring Cloud Gateway's {@code RedisRateLimiter} (one bucket per
 * route and user) and {@code PrincipalNameKeyResolver}.
 */
@Configuration(proxyBeanMethods = false)
public class RateLimitConfig {

    @Bean
    @Primary
    UserKeyResolver userKeyResolver() {
        return new UserKeyResolver();
    }

    /** Reuses Spring Cloud Gateway's token bucket script ({@code request_rate_limiter.lua}). */
    @Bean
    @Primary
    UserRateLimiter userRateLimiter(
            ReactiveStringRedisTemplate redis,
            @Qualifier("redisRequestRateLimiterScript") RedisScript<List<Long>> script,
            EdgeProperties properties) {
        return new UserRateLimiter(redis, script, properties.getRateLimit());
    }
}
