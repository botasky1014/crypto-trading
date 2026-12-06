package com.cryptotrading.common.kafka;

import java.time.Duration;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;

/**
 * Settings of common-kafka ({@code crypto-trading.kafka.*}). Read once at startup.
 *
 * @param retry how often a failing listener is called before the record goes to {@code <topic>.DLT}
 */
@ConfigurationProperties(CommonKafkaProperties.PREFIX)
public record CommonKafkaProperties(@DefaultValue Retry retry) {

    public static final String PREFIX = "crypto-trading.kafka";

    /**
     * Retry of a failing listener.
     *
     * @param maxAttempts calls of the listener in total, the first one included (1 = no retry)
     * @param backoff pause between two calls
     */
    public record Retry(
            @DefaultValue("3") int maxAttempts,
            @DefaultValue("1s") Duration backoff) {}
}
