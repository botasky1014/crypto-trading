package com.cryptotrading.alpaca.config;

import org.springframework.boot.autoconfigure.AutoConfiguration;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;

/** Alpaca integration; a service only needs the starter dependency and the Vault import. */
@AutoConfiguration
@EnableConfigurationProperties(AlpacaProperties.class)
public class AlpacaAutoConfiguration {

    /** Fails the startup when an endpoint is not paper trading / market data (design.md 8.3). */
    @Bean
    AlpacaLiveGuard alpacaLiveGuard(AlpacaProperties properties) {
        return AlpacaLiveGuard.verify(properties);
    }
}
