package com.cryptotrading.ledger.feeadjust;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.BDDMockito.given;

import com.cryptotrading.alpaca.client.AlpacaTradingApi;
import com.cryptotrading.alpaca.model.trading.Account;
import com.cryptotrading.alpaca.model.trading.Activity;
import com.cryptotrading.common.audit.AuditContext;
import com.cryptotrading.events.audit.AuditEvent;
import com.cryptotrading.ledger.AuditRecords;
import com.cryptotrading.ledger.LedgerTestInfrastructure;
import com.cryptotrading.ledger.config.LedgerProperties;
import com.cryptotrading.ledger.job.FeeAdjustJob;
import com.cryptotrading.ledger.job.PlatformInitJob;
import com.cryptotrading.ledger.model.dto.FeeAdjustResult;
import com.cryptotrading.ledger.service.FeeAdjustService;
import com.cryptotrading.ledger.service.LedgerService;
import com.cryptotrading.ledger.service.ProvisionService;
import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.context.TestPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoBean;

/**
 * Daily fee adjustment (P8-T09) against the ledger's database and a Mockito mock of the starter's client: the
 * PLATFORM FEE_ADJUST posting, running again, waiting for Alpaca, {@code start-date}, and the audit record.
 *
 * <p>Start: Alpaca 100,000 USD; PLATFORM initialized from it; alice opened (1,000 USD). Today is adjusted
 * ({@code lag-days} 0, as with alpaca-mock).
 */
@SpringBootTest(properties = {"ledger.fee-adjust.lag-days=0", "ledger.fee-adjust.lookback-days=3"})
@TestPropertySource(locations = "classpath:no-nacos.properties")
class FeeAdjustIntegrationTest {

    @DynamicPropertySource
    static void infrastructure(DynamicPropertyRegistry registry) {
        LedgerTestInfrastructure.register(registry);
    }

    static final String ALICE = "a11ce000-0000-4000-8000-000000000001";
    static final String PLATFORM = "0";

    @MockitoBean
    AlpacaTradingApi alpaca;

    @Autowired
    PlatformInitJob platformInit;

    @Autowired
    ProvisionService provisions;

    @Autowired
    LedgerService ledger;

    @Autowired
    FeeAdjustService feeAdjust;

    @Autowired
    FeeAdjustJob job;

    @Autowired
    LedgerProperties properties;

    @Autowired
    JdbcTemplate jdbc;

    final List<Activity> activities = new ArrayList<>();

    final LocalDate today = LocalDate.now(ZoneOffset.UTC);

    @BeforeEach
    void platformAndAlice() {
        LedgerTestInfrastructure.truncate(jdbc);
        activities.clear();
        properties.getFeeAdjust().setStartDate(null);
        BigDecimal cash = new BigDecimal("100000");
        given(alpaca.getAccount())
                .willReturn(new Account(
                        "a3c1b0f4-5d8e-4b2a-9c6d-7e8f9a0b1c2d",
                        "PA3MOCK00001",
                        "ACTIVE",
                        "ACTIVE",
                        "USD",
                        cash,
                        cash,
                        cash,
                        cash,
                        cash,
                        cash,
                        false,
                        false,
                        null));
        given(alpaca.listPositions()).willReturn(List.of());
        given(alpaca.listActivities(eq(Activity.CRYPTO_FEE), any(), any(), any()))
                .willAnswer(invocation -> List.copyOf(activities));
        assertThat(platformInit.runOnce()).isPresent();
        provisions.provision(ALICE);
    }

    @AfterEach
    void consistent() {
        LedgerTestInfrastructure.assertConsistent(jdbc);
    }

    private void cfee(LocalDate day, String symbol, @Nullable String qty, @Nullable String netAmount) {
        activities.add(new Activity(
                "cfee-" + activities.size(),
                Activity.CRYPTO_FEE,
                null,
                day,
                null,
                symbol,
                qty == null ? null : new BigDecimal(qty),
                null,
                netAmount == null ? null : new BigDecimal(netAmount),
                null,
                null,
                null,
                null,
                null,
                "Coin Pair Transaction Fee (USD)",
                "executed"));
    }

    private BigDecimal platform(String column) {
        return jdbc.queryForObject(
                "SELECT " + column + " FROM account_balance WHERE user_id = '0' AND asset = 'USD'", BigDecimal.class);
    }

    private BigDecimal platformFee() {
        return jdbc.queryForObject(
                "SELECT coalesce(sum(amount), 0) FROM ledger_entry"
                        + " WHERE user_id = '0' AND account_type = 'FEE' AND asset = 'USD'",
                BigDecimal.class);
    }

    private FeeAdjustResult run() {
        return AuditContext.callAsSystem("system:test", feeAdjust::run);
    }

    @Test
    void overchargedFeeGoesBackToPlatformOnce() {
        ledger.chargeFee(1L, ALICE, "USD", new BigDecimal("0.13"));
        ledger.chargeFee(2L, ALICE, "USD", new BigDecimal("0.12"));
        cfee(today, "BTCUSD", null, "-0.1234");
        cfee(today, "ETH/USD", null, "-0.111");
        BigDecimal platformBefore = platform("available");

        job.scheduledRun();

        // ledger 0.25, Alpaca 0.2344: 0.0156 back to PLATFORM's available USD, alice unchanged.
        assertThat(platform("available")).isEqualByComparingTo(platformBefore.add(new BigDecimal("0.0156")));
        assertThat(platformFee()).isEqualByComparingTo("0.2344");
        assertThat(jdbc.queryForList(
                        "SELECT entry_type || ':' || ref_type || ':' || ref_id FROM ledger_entry"
                                + " WHERE entry_type = 'FEE_ADJUST' AND account_type = 'AVAILABLE'",
                        String.class))
                .containsExactly("FEE_ADJUST:FEE_DAY:" + today);
        List<AuditEvent> audit = AuditRecords.of(jdbc, "BALANCE", PLATFORM).stream()
                .filter(event -> event.getAction().equals("FEE_ADJUST"))
                .toList();
        assertThat(audit).singleElement().satisfies(event -> {
            assertThat(event.getAction()).isEqualTo("FEE_ADJUST");
            assertThat(event.getActorId()).isEqualTo("system:ledger-fee-adjust");
            assertThat(event.getReason()).isEqualTo("FEE_DAY:" + today);
        });

        // Again: nothing left to post.
        assertThat(run().posted()).isEmpty();
        assertThat(platformFee()).isEqualByComparingTo("0.2344");
    }

    @Test
    void laterActivitiesAdjustOnlyTheRest() {
        ledger.chargeFee(1L, ALICE, "USD", new BigDecimal("0.25"));
        cfee(today, "BTCUSD", null, "-0.20");
        assertThat(run().posted())
                .singleElement()
                .satisfies(a -> assertThat(a.refund()).isEqualByComparingTo("0.05"));

        // Alpaca posts a late activity of the same day: the ledger's net fee is 0.20, Alpaca's 0.26.
        cfee(today, "BTCUSD", null, "-0.06");
        assertThat(run().posted())
                .singleElement()
                .satisfies(a -> assertThat(a.refund()).isEqualByComparingTo("-0.06"));
        assertThat(platformFee()).isEqualByComparingTo("0.26");
    }

    @Test
    void dayWithoutAlpacaFeesWaits() {
        ledger.chargeFee(1L, ALICE, "USD", new BigDecimal("0.25"));

        FeeAdjustResult result = run();

        assertThat(result.posted()).isEmpty();
        assertThat(result.waiting()).extracting(w -> w.day() + " " + w.asset()).containsExactly(today + " USD");
        assertThat(platformFee()).isEqualByComparingTo("0.25");
    }

    @Test
    void daysBeforeStartDateAreNotAdjusted() {
        cfee(today.minusDays(1), "BTCUSD", null, "-0.30");
        cfee(today, "BTCUSD", null, "-0.20");
        properties.getFeeAdjust().setStartDate(today);

        FeeAdjustResult result = run();

        assertThat(result.first()).isEqualTo(today);
        assertThat(result.posted()).extracting(a -> a.key().day()).containsExactly(today);

        properties.getFeeAdjust().setStartDate(today.plusDays(1));
        assertThat(run().posted()).isEmpty();
    }

    @Test
    void earlierDaysOfTheWindowAreCompared() {
        cfee(today.minusDays(2), "BTCUSD", null, "-0.30");
        cfee(today.minusDays(3), "BTCUSD", null, "-9");

        FeeAdjustResult result = run();

        assertThat(result.first()).isEqualTo(today.minusDays(2));
        assertThat(result.posted()).extracting(a -> a.key().day()).containsExactly(today.minusDays(2));
    }
}
