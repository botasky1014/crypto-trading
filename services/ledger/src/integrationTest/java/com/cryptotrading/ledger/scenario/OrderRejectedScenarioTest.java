package com.cryptotrading.ledger.scenario;

import static org.assertj.core.api.Assertions.assertThat;

import com.cryptotrading.alpaca.client.AlpacaTradingApi;
import com.cryptotrading.events.ledger.BalanceChanged;
import com.cryptotrading.events.order.OrderEvent;
import com.cryptotrading.ledger.LedgerTestInfrastructure;
import com.cryptotrading.ledger.OrderEvents;
import com.cryptotrading.ledger.listener.OrderEventsListener;
import com.cryptotrading.ledger.model.dto.Posting;
import com.cryptotrading.ledger.model.dto.PostingLeg;
import com.cryptotrading.ledger.model.enums.AccountType;
import com.cryptotrading.ledger.model.enums.EntryType;
import com.cryptotrading.ledger.service.LedgerService;
import com.cryptotrading.ledger.service.PostingService;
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
 * Key scenario 4 (design.md 13, P5-T05): the order's funds were frozen, then Alpaca rejected the order. The
 * OrderRejected event releases the whole freeze, the balance is back to what it was, the browser is told
 * (BalanceChanged), and a redelivered event changes nothing. The order side (rejection by alpaca-mock's
 * {@code reject_rate}, the event) is covered by the order service's OrderSubmitIntegrationTest.
 */
@SpringBootTest
@TestPropertySource(locations = "classpath:no-nacos.properties")
class OrderRejectedScenarioTest {

    @DynamicPropertySource
    static void infrastructure(DynamicPropertyRegistry registry) {
        LedgerTestInfrastructure.register(registry);
    }

    @MockitoBean
    AlpacaTradingApi alpaca;

    @MockitoBean
    JwtDecoder jwtDecoder;

    @Autowired
    OrderEventsListener listener;

    @Autowired
    LedgerService ledger;

    @Autowired
    PostingService postings;

    @Autowired
    JdbcTemplate jdbc;

    static final String ALICE = "a11ce000-0000-4000-8000-000000000004";

    @BeforeEach
    void aliceWithFunds() {
        LedgerTestInfrastructure.truncate(jdbc);
        postings.post(new Posting(
                EntryType.BALANCE_INIT,
                "ALPACA_ACCOUNT",
                "test",
                List.of(
                        new PostingLeg("0", "USD", AccountType.AVAILABLE, new BigDecimal("100000")),
                        new PostingLeg("0", "USD", AccountType.EXTERNAL, new BigDecimal("-100000")))));
        ledger.allocate(ALICE, new BigDecimal("1000"), "PROVISION", ALICE);
    }

    @Test
    void rejectedOrderReleasesTheWholeFreeze() {
        ledger.freeze(42, ALICE, "USD", new BigDecimal("501.25"));
        assertThat(balance("available")).isEqualByComparingTo("498.75");
        assertThat(balance("frozen")).isEqualByComparingTo("501.25");
        OrderEvent rejected = OrderEvents.rejected(42, ALICE, "BUY");

        listener.onOrderEvent(rejected);

        assertThat(balance("available")).isEqualByComparingTo("1000");
        assertThat(balance("frozen")).isZero();
        assertThat(jdbc.queryForMap("SELECT status, consumed, released FROM balance_freeze WHERE order_id = 42"))
                .containsEntry("status", "CLOSED")
                .hasEntrySatisfying("consumed", v -> assertThat((BigDecimal) v).isZero())
                .hasEntrySatisfying("released", v -> assertThat((BigDecimal) v).isEqualByComparingTo("501.25"));
        BalanceChanged last = LedgerTestInfrastructure.events(jdbc).getLast();
        assertThat(last.getUserId()).isEqualTo(ALICE);
        assertThat(last.getEntryType()).isEqualTo("UNFREEZE");
        assertThat(last.getAvailable()).isEqualByComparingTo("1000");
        assertThat(last.getFrozen()).isZero();

        // Redelivered (at-least-once): nothing more.
        long entries = jdbc.queryForObject("SELECT count(*) FROM ledger_entry", Long.class);
        listener.onOrderEvent(rejected);
        assertThat(jdbc.queryForObject("SELECT count(*) FROM ledger_entry", Long.class))
                .isEqualTo(entries);
        assertThat(balance("available")).isEqualByComparingTo("1000");
        LedgerTestInfrastructure.assertConsistent(jdbc);
    }

    @Test
    void rejectedOrderWithoutAFreezeChangesNothing() {
        long entries = jdbc.queryForObject("SELECT count(*) FROM ledger_entry", Long.class);

        listener.onOrderEvent(OrderEvents.rejected(43, ALICE, "BUY"));

        assertThat(jdbc.queryForObject("SELECT count(*) FROM ledger_entry", Long.class))
                .isEqualTo(entries);
        assertThat(balance("available")).isEqualByComparingTo("1000");
    }

    private BigDecimal balance(String column) {
        return jdbc.queryForObject(
                "SELECT " + column + " FROM account_balance WHERE user_id = ? AND asset = 'USD'",
                BigDecimal.class,
                ALICE);
    }
}
