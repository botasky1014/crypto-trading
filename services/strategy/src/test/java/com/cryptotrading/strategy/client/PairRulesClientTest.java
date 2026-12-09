package com.cryptotrading.strategy.client;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;

class PairRulesClientTest {

    @Test
    void readsActivePairsAsMarketDataWritesThem() {
        assertThat(PairRulesClient.parse(
                        "BTC/USD",
                        "{\"status\":\"ACTIVE\",\"minOrderSize\":\"0.0001\",\"qtyIncrement\":\"0.000001\","
                                + "\"priceIncrement\":\"0.01\",\"minOrderNotional\":10}"))
                .hasValueSatisfying(rules -> {
                    assertThat(rules.minOrderSize()).isEqualByComparingTo("0.0001");
                    assertThat(rules.priceIncrement()).isEqualByComparingTo("0.01");
                    assertThat(rules.minOrderNotional()).isEqualByComparingTo("10");
                });
    }

    @Test
    void inactiveOrIncompletePairsAreNotTradable() {
        assertThat(PairRulesClient.parse(
                        "X/USD",
                        "{\"status\":\"INACTIVE\",\"minOrderSize\":\"1\",\"qtyIncrement\":\"1\","
                                + "\"priceIncrement\":\"0.01\"}"))
                .isEmpty();
        assertThat(PairRulesClient.parse("X/USD", "{\"status\":\"ACTIVE\",\"minOrderSize\":\"1\"}"))
                .isEmpty();
        assertThat(PairRulesClient.parse(
                        "X/USD",
                        "{\"status\":\"ACTIVE\",\"minOrderSize\":\"1\",\"qtyIncrement\":\"0\","
                                + "\"priceIncrement\":\"0.01\"}"))
                .isEmpty();
    }
}
