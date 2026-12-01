package com.cryptotrading.alpaca.config;

import com.cryptotrading.alpaca.ratelimit.AlpacaRateLimiter;
import com.cryptotrading.alpaca.ratelimit.RedisAlpacaRateLimiter;
import io.micrometer.core.instrument.MeterRegistry;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.boot.autoconfigure.AutoConfiguration;
import org.springframework.boot.autoconfigure.condition.ConditionalOnBean;
import org.springframework.boot.autoconfigure.condition.ConditionalOnMissingBean;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.boot.data.redis.autoconfigure.DataRedisAutoConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.data.redis.core.StringRedisTemplate;

/** The shared two-level token bucket (design.md 5.6), on the service's Redis. */
@AutoConfiguration(after = DataRedisAutoConfiguration.class)
@ConditionalOnBean(StringRedisTemplate.class)
@EnableConfigurationProperties(AlpacaProperties.class)
public class AlpacaRateLimiterAutoConfiguration {

    @Bean
    @ConditionalOnMissingBean
    AlpacaRateLimiter alpacaRateLimiter(
            StringRedisTemplate redis, AlpacaProperties properties, ObjectProvider<MeterRegistry> meterRegistry) {
        return new RedisAlpacaRateLimiter(redis, properties, meterRegistry.getIfAvailable());
    }
}
