package com.cryptotrading.alpacaprobe.config;

import java.util.Locale;

/**
 * Where the probe connects, chosen with {@code --target=paper|mock} (default mock). The target is the active
 * Spring profile: {@code application-paper.yml} / {@code application-mock.yml} set the endpoints and keys.
 * Live trading is not a target: the starter's live guard rejects every non-paper Alpaca endpoint.
 */
public enum ProbeTarget {
    PAPER("paper"),
    MOCK("mock");

    public static final String PROPERTY = "target";

    private final String value;

    ProbeTarget(String value) {
        this.value = value;
    }

    public String value() {
        return value;
    }

    public static ProbeTarget parse(String value) {
        for (ProbeTarget target : values()) {
            if (target.value.equals(value.toLowerCase(Locale.ROOT))) {
                return target;
            }
        }
        throw new IllegalArgumentException("--target must be paper or mock, got '" + value + "'");
    }
}
