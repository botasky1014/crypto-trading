package com.cryptotrading.alpaca.model;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatIllegalArgumentException;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;

class SymbolTest {

    /** The five default pairs (design.md 5.2.3) in all three formats. */
    @ParameterizedTest
    @CsvSource({
        "BTC/USD, BTC-USD, BTC%2FUSD, BTC, USD",
        "ETH/USD, ETH-USD, ETH%2FUSD, ETH, USD",
        "SOL/USD, SOL-USD, SOL%2FUSD, SOL, USD",
        "LTC/USD, LTC-USD, LTC%2FUSD, LTC, USD",
        "DOGE/USD, DOGE-USD, DOGE%2FUSD, DOGE, USD"
    })
    void convertsBetweenTheThreeFormats(String alpaca, String path, String encoded, String base, String quote) {
        Symbol symbol = new Symbol(base, quote);

        assertThat(symbol.value()).isEqualTo(alpaca);
        assertThat(symbol.toString()).isEqualTo(alpaca);
        assertThat(symbol.toPath()).isEqualTo(path);
        assertThat(symbol.toUrlEncoded()).isEqualTo(encoded);

        assertThat(Symbol.parse(alpaca)).isEqualTo(symbol);
        assertThat(Symbol.fromPath(path)).isEqualTo(symbol);
        assertThat(Symbol.fromUrlEncoded(encoded)).isEqualTo(symbol);
        assertThat(Symbol.fromPath(Symbol.parse(alpaca).toPath()).value()).isEqualTo(alpaca);
    }

    @Test
    void acceptsDigitsAndOtherQuoteCurrencies() {
        assertThat(Symbol.parse("1INCH/USDT")).isEqualTo(new Symbol("1INCH", "USDT"));
        assertThat(Symbol.fromPath("ETH-BTC").value()).isEqualTo("ETH/BTC");
    }

    @ParameterizedTest
    @ValueSource(strings = {"BTCUSD", "BTC-USD", "BTC/USD/EUR", "/USD", "BTC/", "btc/usd", " BTC/USD", "BTC/US D", ""})
    void rejectsInvalidAlpacaValues(String value) {
        assertThatIllegalArgumentException().isThrownBy(() -> Symbol.parse(value));
    }

    @ParameterizedTest
    @ValueSource(strings = {"BTC/USD", "BTCUSD", "BTC-USD-EUR", "-USD", "btc-usd"})
    void rejectsInvalidPathValues(String value) {
        assertThatIllegalArgumentException().isThrownBy(() -> Symbol.fromPath(value));
    }
}
