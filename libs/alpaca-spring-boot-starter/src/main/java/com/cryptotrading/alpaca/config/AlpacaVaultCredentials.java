package com.cryptotrading.alpaca.config;

import java.util.Map;
import org.springframework.boot.EnvironmentPostProcessor;
import org.springframework.boot.SpringApplication;
import org.springframework.core.env.ConfigurableEnvironment;
import org.springframework.core.env.MapPropertySource;

/**
 * Maps the fields of the Vault secret {@code secret/crypto-trading/alpaca} to the Alpaca properties.
 *
 * <p>A service imports the secret with {@code spring.config.import: vault://secret/crypto-trading/alpaca};
 * Spring Cloud Vault exposes its fields as the top-level properties {@code key-id} and {@code secret-key}.
 * This adds, with the lowest precedence, {@code alpaca.key-id=${key-id:}} and
 * {@code alpaca.secret-key=${secret-key:}}, so setting {@code alpaca.*} directly (tests) still wins.
 *
 * <p>Not done with the import's {@code ?prefix=alpaca.} option: Spring Cloud Vault 5.0.4 applies the prefix
 * but also keeps the query in the Vault path, so the secret is never found (P2-T02, compatibility.md).
 */
public class AlpacaVaultCredentials implements EnvironmentPostProcessor {

    static final String PROPERTY_SOURCE_NAME = "alpacaVaultCredentials";

    static final Map<String, Object> MAPPING = Map.of(
            AlpacaProperties.PREFIX + ".key-id", "${key-id:}",
            AlpacaProperties.PREFIX + ".secret-key", "${secret-key:}");

    @Override
    public void postProcessEnvironment(ConfigurableEnvironment environment, SpringApplication application) {
        if (!environment.getPropertySources().contains(PROPERTY_SOURCE_NAME)) {
            environment.getPropertySources().addLast(new MapPropertySource(PROPERTY_SOURCE_NAME, MAPPING));
        }
    }
}
