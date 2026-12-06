package com.cryptotrading.alpacaprobe;

import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;

/**
 * alpaca-probe: talks to the Alpaca paper account or alpaca-mock from the command line (P2-T08).
 * {@code --target=paper|mock} (default mock) selects where; see docs/alpaca-mock/alpaca-probe.md.
 */
@SpringBootApplication
public class AlpacaProbeApplication {

    public static void main(String[] args) {
        System.exit(SpringApplication.exit(SpringApplication.run(AlpacaProbeApplication.class, args)));
    }
}
