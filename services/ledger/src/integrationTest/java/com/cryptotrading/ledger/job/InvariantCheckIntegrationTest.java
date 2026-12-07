package com.cryptotrading.ledger.job;

import static org.assertj.core.api.Assertions.assertThat;

import com.cryptotrading.alpaca.client.AlpacaTradingApi;
import com.cryptotrading.ledger.LedgerTestInfrastructure;
import com.cryptotrading.ledger.model.dto.InvariantCheckResult;
import com.cryptotrading.ledger.model.dto.Posting;
import com.cryptotrading.ledger.model.dto.PostingLeg;
import com.cryptotrading.ledger.model.enums.AccountType;
import com.cryptotrading.ledger.model.enums.EntryType;
import com.cryptotrading.ledger.service.LedgerService;
import com.cryptotrading.ledger.service.PostingService;
import com.cryptotrading.ledger.service.ProvisionService;
import io.micrometer.core.instrument.MeterRegistry;
import java.math.BigDecimal;
import java.util.List;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.oauth2.jwt.JwtDecoder;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.context.TestPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoBean;

/**
 * The daily invariant check (P4-T08) on a healthy ledger and on data broken by hand, one invariant at a time.
 * ledger_entry is append-only, but INSERT is allowed, which is enough to break invariant 1.
 */
@SpringBootTest
@TestPropertySource(locations = "classpath:no-nacos.properties")
class InvariantCheckIntegrationTest {

    @DynamicPropertySource
    static void infrastructure(DynamicPropertyRegistry registry) {
        LedgerTestInfrastructure.register(registry);
    }

    static final String ALICE = "a11ce000-0000-4000-8000-000000000001";

    @MockitoBean
    AlpacaTradingApi alpaca;

    @MockitoBean
    JwtDecoder jwtDecoder;

    @Autowired
    InvariantCheckJob job;

    @Autowired
    PostingService postings;

    @Autowired
    ProvisionService provisions;

    @Autowired
    LedgerService ledger;

    @Autowired
    MeterRegistry meters;

    @Autowired
    JdbcTemplate jdbc;

    @BeforeEach
    void healthyLedger() {
        LedgerTestInfrastructure.truncate(jdbc);
        postings.post(new Posting(
                EntryType.RECONCILE,
                "TEST",
                "fund",
                List.of(
                        new PostingLeg("0", "USD", AccountType.AVAILABLE, new BigDecimal("5000")),
                        new PostingLeg("0", "USD", AccountType.EXTERNAL, new BigDecimal("-5000")))));
        provisions.provision(ALICE);
        ledger.freeze(1, ALICE, "USD", new BigDecimal("100"));
    }

    private InvariantCheckResult check() {
        return job.runOnce().orElseThrow();
    }

    private double violations(int invariant) {
        return meters.get("ledger.invariant.violations")
                .tag("invariant", Integer.toString(invariant))
                .gauge()
                .value();
    }

    private double checks(String result) {
        return meters.get("ledger.invariant.checks")
                .tag("result", result)
                .counter()
                .count();
    }

    @Test
    void healthyLedgerPasses() {
        double ok = checks("ok");

        assertThat(check()).isEqualTo(new InvariantCheckResult(0, 0, 0));

        assertThat(checks("ok") - ok).isEqualTo(1);
        assertThat(violations(1)).isZero();
        assertThat(violations(3)).isZero();
    }

    @Test
    void unbalancedPostingIsFound() {
        double violated = checks("violated");
        // An EXTERNAL entry without a counterpart: the posting no longer sums to 0 (balances are not involved).
        jdbc.update("""
                INSERT INTO ledger_entry (tx_id, user_id, asset, account_type, amount, entry_type, created_at, created_by)
                SELECT tx_id, user_id, asset, 'EXTERNAL', 5, entry_type, now(), 'test'
                FROM ledger_entry WHERE entry_type = 'FREEZE' LIMIT 1
                """);

        assertThat(check()).isEqualTo(new InvariantCheckResult(1, 0, 0));

        assertThat(checks("violated") - violated).isEqualTo(1);
        assertThat(violations(1)).isEqualTo(1.0);
    }

    @Test
    void balanceThatDiffersFromItsEntriesIsFound() {
        jdbc.update("UPDATE account_balance SET available = available + 1 WHERE user_id = ? AND asset = 'USD'", ALICE);
        jdbc.update("UPDATE account_balance SET frozen = frozen + 2 WHERE user_id = '0' AND asset = 'USD'");

        assertThat(check()).isEqualTo(new InvariantCheckResult(0, 0, 2));
        assertThat(violations(3)).isEqualTo(2.0);

        // Fixed again: the next check clears the gauge.
        jdbc.update("UPDATE account_balance SET available = available - 1 WHERE user_id = ? AND asset = 'USD'", ALICE);
        jdbc.update("UPDATE account_balance SET frozen = frozen - 2 WHERE user_id = '0' AND asset = 'USD'");
        assertThat(check().ok()).isTrue();
        assertThat(violations(3)).isZero();
    }

    @Test
    void negativeBalanceIsFound() {
        // Only possible without the CHECK constraint: the check is the second line of defence.
        jdbc.execute("ALTER TABLE account_balance DROP CONSTRAINT account_balance_non_negative");
        try {
            jdbc.update("UPDATE account_balance SET frozen = -1 WHERE user_id = ? AND asset = 'DOGE'", ALICE);

            // Also off its entries (which sum to 0).
            assertThat(check()).isEqualTo(new InvariantCheckResult(0, 1, 1));
            assertThat(violations(2)).isEqualTo(1.0);
        } finally {
            jdbc.update("UPDATE account_balance SET frozen = 0 WHERE frozen < 0");
            jdbc.execute("ALTER TABLE account_balance ADD CONSTRAINT account_balance_non_negative"
                    + " CHECK (available >= 0 AND frozen >= 0)");
        }
    }
}
