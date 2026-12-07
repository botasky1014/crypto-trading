package com.cryptotrading.marketdata.push;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

class ChannelsTest {

    static final List<String> SYMBOLS = List.of("BTC/USD", "ETH/USD");

    @ParameterizedTest
    @ValueSource(
            strings = {
                "ticker:BTC/USD",
                "book:ETH/USD",
                "trades:BTC/USD",
                "bars:BTC/USD:1m",
                "bars:BTC/USD:5m",
                "bars:ETH/USD:15m",
                "bars:ETH/USD:1h"
            })
    void acceptsMarketChannelsOfConfiguredPairs(String channel) {
        assertThat(Channels.isSubscribable(channel, SYMBOLS)).isTrue();
    }

    @ParameterizedTest
    @ValueSource(
            strings = {
                "ticker:DOGE/USD",
                "ticker:BTC-USD",
                "book:",
                "bars:BTC/USD",
                "bars:BTC/USD:2m",
                "bars:BTC/USD:1d",
                "user:orders",
                "trades:DOGE/USD",
                ""
            })
    void rejectsEverythingElse(String channel) {
        assertThat(Channels.isSubscribable(channel, SYMBOLS)).isFalse();
    }
}
