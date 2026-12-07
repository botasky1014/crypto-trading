package com.cryptotrading.ledger.client;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import org.junit.jupiter.api.Test;

class AlpacaAccountClientTest {

    @Test
    void positionSymbolIsTheHeldAsset() {
        assertThat(AlpacaAccountClient.asset("BTCUSD")).isEqualTo("BTC");
        assertThat(AlpacaAccountClient.asset("DOGEUSD")).isEqualTo("DOGE");
        assertThat(AlpacaAccountClient.asset("ETH/USD")).isEqualTo("ETH");
    }

    @Test
    void unexpectedSymbolIsRefused() {
        assertThatThrownBy(() -> AlpacaAccountClient.asset("USD")).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> AlpacaAccountClient.asset("AAPL")).isInstanceOf(IllegalArgumentException.class);
    }
}
