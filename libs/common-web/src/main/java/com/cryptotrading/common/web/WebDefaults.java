package com.cryptotrading.common.web;

import java.util.Map;
import org.springframework.boot.EnvironmentPostProcessor;
import org.springframework.boot.SpringApplication;
import org.springframework.core.env.ConfigurableEnvironment;
import org.springframework.core.env.MapPropertySource;

/**
 * Default web settings for services behind the gateway. Added with the lowest precedence, so the
 * service's own configuration wins (the gateway itself sets {@code none}).
 *
 * <p>{@code server.forward-headers-strategy=native}: Tomcat's {@code RemoteIpValve} applies the
 * {@code X-Forwarded-For / -Proto / -Host / -Port} headers that the gateway adds, but only when the
 * connection comes from an internal proxy address (loopback and private ranges). So a service sees
 * the browser's address as the client IP (audit, design.md 5.9.2) and builds its links, e.g. the
 * OpenAPI server URL used by Swagger UI, for the gateway's address rather than its own.
 */
public class WebDefaults implements EnvironmentPostProcessor {

    static final String PROPERTY_SOURCE_NAME = "commonWebDefaults";

    static final Map<String, Object> DEFAULTS = Map.of("server.forward-headers-strategy", "native");

    @Override
    public void postProcessEnvironment(ConfigurableEnvironment environment, SpringApplication application) {
        if (!environment.getPropertySources().contains(PROPERTY_SOURCE_NAME)) {
            environment.getPropertySources().addLast(new MapPropertySource(PROPERTY_SOURCE_NAME, DEFAULTS));
        }
    }
}
