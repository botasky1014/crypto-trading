package com.cryptotrading.risk.service.impl;

import static org.assertj.core.api.Assertions.assertThat;

import com.cryptotrading.risk.model.dto.PortfolioSnapshot;
import java.time.LocalDate;
import java.util.HashMap;
import java.util.Map;
import org.junit.jupiter.api.Test;

/** Reading ledger's cache {@code pf:summary:{userId}} (P7-T02). */
class PortfolioServiceImplTest {

    static final LocalDate TODAY = LocalDate.parse("2026-12-09");

    static Map<Object, Object> summary() {
        Map<Object, Object> fields = new HashMap<>();
        fields.put("initialFunds", "1000.000000000000000000");
        fields.put("equity", "950.5");
        fields.put("realizedPnlToday", "-120.25");
        fields.put("day", "2026-12-09");
        fields.put("asOf", "2026-12-09T08:00:00Z");
        fields.put("value:BTC", "700.5");
        fields.put("share:BTC", "0.7370");
        fields.put("value:USD", "250");
        return fields;
    }

    @Test
    void aCompleteEntryGivesTheFigures() {
        PortfolioSnapshot snapshot = PortfolioServiceImpl.fromCache(summary(), TODAY);

        assertThat(snapshot).isNotNull();
        assertThat(snapshot.initialFunds()).isEqualByComparingTo("1000");
        assertThat(snapshot.totalValue()).isEqualByComparingTo("950.5");
        // A loss is positive.
        assertThat(snapshot.realizedLossToday()).isEqualByComparingTo("120.25");
        assertThat(snapshot.valueOf("BTC")).isEqualByComparingTo("700.5");
        assertThat(snapshot.valueOf("ETH")).isZero();
        assertThat(snapshot.assetValues()).containsOnlyKeys("BTC", "USD");
    }

    @Test
    void aProfitIsNoLoss() {
        Map<Object, Object> fields = summary();
        fields.put("realizedPnlToday", "30");

        assertThat(PortfolioServiceImpl.fromCache(fields, TODAY).realizedLossToday())
                .isZero();
    }

    @Test
    void theLossOfAnotherDayDoesNotCount() {
        assertThat(PortfolioServiceImpl.fromCache(summary(), TODAY.plusDays(1)).realizedLossToday())
                .isZero();
    }

    @Test
    void aMissingOrIncompleteEntryAsksLedger() {
        assertThat(PortfolioServiceImpl.fromCache(Map.of(), TODAY)).isNull();
        for (String field : new String[] {"initialFunds", "equity", "realizedPnlToday", "day"}) {
            Map<Object, Object> fields = summary();
            fields.remove(field);
            assertThat(PortfolioServiceImpl.fromCache(fields, TODAY)).as(field).isNull();
        }
        Map<Object, Object> malformed = summary();
        malformed.put("value:BTC", "abc");
        assertThat(PortfolioServiceImpl.fromCache(malformed, TODAY)).isNull();
    }
}
