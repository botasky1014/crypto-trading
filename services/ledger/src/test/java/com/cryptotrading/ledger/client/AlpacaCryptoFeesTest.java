package com.cryptotrading.ledger.client;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.BDDMockito.given;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;

import com.cryptotrading.alpaca.client.AlpacaTradingApi;
import com.cryptotrading.alpaca.model.trading.Activity;
import com.cryptotrading.ledger.model.FeeAdjustments.DayAsset;
import java.math.BigDecimal;
import java.time.Instant;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.Test;

class AlpacaCryptoFeesTest {

    static final LocalDate DAY = LocalDate.parse("2026-12-10");

    final AlpacaTradingApi api = mock(AlpacaTradingApi.class);
    final BackgroundTokens tokens = mock(BackgroundTokens.class);
    final AlpacaAccountClient client = new AlpacaAccountClient(api, tokens);

    static Activity cfee(String id, LocalDate date, String symbol, @Nullable String qty, @Nullable String netAmount) {
        return new Activity(
                id,
                Activity.CRYPTO_FEE,
                null,
                date,
                null,
                symbol,
                qty == null ? null : new BigDecimal(qty),
                new BigDecimal("1884.5"),
                netAmount == null ? null : new BigDecimal(netAmount),
                null,
                null,
                null,
                null,
                null,
                "Coin Pair Transaction Fee",
                "executed");
    }

    @Test
    void buyFeesAreInTheBaseAssetAndSellFeesInUsd() {
        given(api.listActivities(eq(Activity.CRYPTO_FEE), any(), any(), isNull()))
                .willReturn(List.of(
                        // Alpaca's documented example: a buy's fee, net_amount 0.
                        cfee("1", DAY, "ETHUSD", "-0.000195", "0"),
                        cfee("2", DAY, "ETHUSD", "-0.000005", "0"),
                        cfee("3", DAY, "BTC/USD", null, "-0.12"),
                        cfee("4", DAY.minusDays(1), "BTCUSD", null, "-0.5"),
                        cfee("5", DAY.plusDays(1), "BTCUSD", null, "-0.7")));

        Map<DayAsset, BigDecimal> fees = client.cryptoFees(DAY.minusDays(1), DAY);

        assertThat(fees)
                .containsOnlyKeys(
                        new DayAsset(DAY, "ETH"), new DayAsset(DAY, "USD"), new DayAsset(DAY.minusDays(1), "USD"));
        assertThat(fees.get(new DayAsset(DAY, "ETH"))).isEqualByComparingTo("0.0002");
        assertThat(fees.get(new DayAsset(DAY, "USD"))).isEqualByComparingTo("0.12");
        assertThat(fees.get(new DayAsset(DAY.minusDays(1), "USD"))).isEqualByComparingTo("0.5");
    }

    @Test
    void queryCoversADayMoreOnBothSides() {
        given(api.listActivities(any(), any(), any(), any())).willReturn(List.of());

        client.cryptoFees(DAY.minusDays(2), DAY);

        verify(api)
                .listActivities(
                        Activity.CRYPTO_FEE,
                        Instant.parse("2026-12-07T00:00:00Z"),
                        Instant.parse("2026-12-12T00:00:00Z"),
                        null);
        verify(tokens).acquire();
    }

    @Test
    void fullPagesAreFollowedByTheLastId() {
        List<Activity> full = new ArrayList<>();
        for (int i = 0; i < AlpacaAccountClient.ACTIVITY_PAGE_SIZE; i++) {
            full.add(cfee("a" + i, DAY, "BTCUSD", null, "-0.01"));
        }
        given(api.listActivities(eq(Activity.CRYPTO_FEE), any(), any(), isNull()))
                .willReturn(full);
        given(api.listActivities(eq(Activity.CRYPTO_FEE), any(), any(), eq("a99")))
                .willReturn(List.of(cfee("b", DAY, "BTCUSD", null, "-1")));

        Map<DayAsset, BigDecimal> fees = client.cryptoFees(DAY, DAY);

        assertThat(fees.get(new DayAsset(DAY, "USD"))).isEqualByComparingTo("2");
        verify(tokens, times(2)).acquire();
    }

    @Test
    void quoteOfBothSymbolForms() {
        assertThat(AlpacaAccountClient.quote("ETHUSD")).isEqualTo("USD");
        assertThat(AlpacaAccountClient.quote("ETH/USD")).isEqualTo("USD");
    }
}
