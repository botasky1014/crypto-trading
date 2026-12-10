package com.cryptotrading.observabilityprobe;

import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;

/** A service with nothing but common-observability (P8-T07, key scenario 11). */
@SpringBootApplication
public class ObservabilityProbeApplication {

    public static void main(String[] args) {
        SpringApplication.run(ObservabilityProbeApplication.class, args);
    }
}
