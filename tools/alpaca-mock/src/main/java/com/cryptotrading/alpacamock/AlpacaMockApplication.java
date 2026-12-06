package com.cryptotrading.alpacamock;

import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.boot.context.properties.ConfigurationPropertiesScan;

/** alpaca-mock: an in-memory stand-in for Alpaca's crypto paper trading (design.md 5.8). */
@SpringBootApplication
@ConfigurationPropertiesScan
public class AlpacaMockApplication {

    public static void main(String[] args) {
        SpringApplication.run(AlpacaMockApplication.class, args);
    }
}
