package com.cryptotrading.strategy.config;

import java.util.ArrayList;
import java.util.List;
import lombok.Getter;
import lombok.Setter;
import org.springframework.boot.context.properties.ConfigurationProperties;

/** strategy business settings (design.md 5.10); {@code strategy.*}, Nacos {@code strategy.yaml}, applied on change. */
@Getter
@Setter
@ConfigurationProperties(StrategyProperties.PREFIX)
public class StrategyProperties {

    public static final String PREFIX = "strategy";

    /** At most this many RUNNING instances per user (design.md 5.7.2). */
    private int maxRunningPerUser = 5;

    private Dca dca = new Dca();

    @Getter
    @Setter
    public static class Dca {

        /** Intervals a DCA instance may use: a subset of the schema's 1h, 1d, 1w. */
        private List<String> intervals = new ArrayList<>(List.of("1h", "1d", "1w"));
    }
}
