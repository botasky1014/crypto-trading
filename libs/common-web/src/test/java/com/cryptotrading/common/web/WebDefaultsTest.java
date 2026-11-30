package com.cryptotrading.common.web;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.Map;
import org.junit.jupiter.api.Test;
import org.springframework.boot.SpringApplication;
import org.springframework.core.env.MapPropertySource;
import org.springframework.core.env.StandardEnvironment;

class WebDefaultsTest {

    private static final String STRATEGY = "server.forward-headers-strategy";

    @Test
    void servicesHonorTheForwardedHeadersOfTheGateway() {
        StandardEnvironment environment = new StandardEnvironment();

        new WebDefaults().postProcessEnvironment(environment, new SpringApplication());

        assertThat(environment.getProperty(STRATEGY)).isEqualTo("native");
    }

    @Test
    void serviceConfigurationWins() {
        StandardEnvironment environment = new StandardEnvironment();
        environment.getPropertySources().addFirst(new MapPropertySource("service", Map.of(STRATEGY, "none")));

        new WebDefaults().postProcessEnvironment(environment, new SpringApplication());

        assertThat(environment.getProperty(STRATEGY)).isEqualTo("none");
    }
}
