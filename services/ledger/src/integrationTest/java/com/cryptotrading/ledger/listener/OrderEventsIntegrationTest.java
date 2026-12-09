package com.cryptotrading.ledger.listener;

import static org.assertj.core.api.Assertions.assertThat;

import com.cryptotrading.alpaca.client.AlpacaTradingApi;
import com.cryptotrading.events.order.OrderEvent;
import com.cryptotrading.ledger.AuditRecords;
import com.cryptotrading.ledger.LedgerTestInfrastructure;
import com.cryptotrading.ledger.OrderEvents;
import com.cryptotrading.ledger.model.dto.Posting;
import com.cryptotrading.ledger.model.dto.PostingLeg;
import com.cryptotrading.ledger.model.enums.AccountType;
import com.cryptotrading.ledger.model.enums.EntryType;
import com.cryptotrading.ledger.service.LedgerService;
import com.cryptotrading.ledger.service.PostingService;
import java.math.BigDecimal;
import java.util.List;
import java.util.Map;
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
 * Fills and final states from order.events (P5-T05) against real PostgreSQL: buy and sell fills move the frozen and
 * received assets, the estimated fee (0.25%) goes from the received asset to PLATFORM's FEE account, final states
 * release what is still frozen, and a redelivered event changes nothing.
 */
@SpringBootTest
@TestPropertySource(locations = "classpath:no-nacos.properties")
class OrderEventsIntegrationTest {

    @DynamicPropertySource
    static void infrastructure(DynamicPropertyRegistry registry) {
        LedgerTestInfrastructure.register(registry);
    }

    // Same bean overrides as LedgerServiceIntegrationTest, so both share one application context.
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

    static final String ALICE = "a11ce000-0000-4000-8000-000000000005";

    @BeforeEach
    void aliceWithFunds() {
        LedgerTestInfrastructure.truncate(jdbc);
        postings.post(new Posting(
                EntryType.BALANCE_INIT,
                "ALPACA_ACCOUNT",
                "test",
                List.of(
                        new PostingLeg("0", "USD", AccountType.AVAILABLE, new BigDecimal("100000")),
                        new PostingLeg("0", "USD", AccountType.EXTERNAL, new BigDecimal("-100000")),
                        new PostingLeg("0", "BTC", AccountType.AVAILABLE, new BigDecimal("0.5")),
                        new PostingLeg("0", "BTC", AccountType.EXTERNAL, new BigDecimal("-0.5")))));
        ledger.allocate(ALICE, new BigDecimal("1000"), "PROVISION", ALICE);
    }

    @Test
    void partialThenFullBuyFillReleasesTheRest() {
        // 0.01 BTC at about 50,000: 500 USD plus the freeze's buffer.
        ledger.freeze(1, ALICE, "USD", new BigDecimal("501.25"));

        listener.onOrderEvent(OrderEvents.fill(1, ALICE, "BUY", "PARTIALLY_FILLED", "0.004", "50000", "0.004"));

        assertThat(available(ALICE, "USD")).isEqualByComparingTo("498.75");
        assertThat(frozen(ALICE, "USD")).isEqualByComparingTo("301.25");
        // 0.004 BTC less 0.25%.
        assertThat(available(ALICE, "BTC")).isEqualByComparingTo("0.00399");
        assertThat(platformFees("BTC")).isEqualByComparingTo("0.00001");
        assertThat(freeze(1)).containsEntry("status", "ACTIVE");

        listener.onOrderEvent(OrderEvents.fill(1, ALICE, "BUY", "FILLED", "0.006", "50000", "0.01"));

        assertThat(available(ALICE, "USD")).isEqualByComparingTo("500");
        assertThat(frozen(ALICE, "USD")).isZero();
        assertThat(available(ALICE, "BTC")).isEqualByComparingTo("0.009975");
        assertThat(platformFees("BTC")).isEqualByComparingTo("0.000025");
        Map<String, Object> freeze = freeze(1);
        assertThat(freeze).containsEntry("status", "CLOSED");
        assertThat((BigDecimal) freeze.get("consumed")).isEqualByComparingTo("500");
        assertThat((BigDecimal) freeze.get("released")).isEqualByComparingTo("1.25");
        assertThat(entryTypes(1)).containsExactly("FREEZE", "TRADE", "FEE", "TRADE", "FEE", "UNFREEZE");
        LedgerTestInfrastructure.assertConsistent(jdbc);
    }

    @Test
    void fillBeforeItsPartialFillReleasesOnlyAfterBoth() {
        // Key scenario 2 (design.md 13): Alpaca's fill (0.006) arrives before the partial_fill (0.004).
        ledger.freeze(7, ALICE, "USD", new BigDecimal("501.25"));

        listener.onOrderEvent(OrderEvents.fill(7, ALICE, "BUY", "FILLED", "0.006", "50000", "0.01"));

        assertThat(frozen(ALICE, "USD")).as("0.004 not booked yet").isEqualByComparingTo("201.25");
        assertThat(freeze(7)).containsEntry("status", "ACTIVE");

        listener.onOrderEvent(OrderEvents.fill(7, ALICE, "BUY", "FILLED", "0.004", "50000", "0.01"));

        // The same as in order (partialThenFullBuyFillReleasesTheRest).
        assertThat(available(ALICE, "USD")).isEqualByComparingTo("500");
        assertThat(frozen(ALICE, "USD")).isZero();
        assertThat(available(ALICE, "BTC")).isEqualByComparingTo("0.009975");
        assertThat(freeze(7)).containsEntry("status", "CLOSED");
        assertThat((BigDecimal) freeze(7).get("released")).isEqualByComparingTo("1.25");
        LedgerTestInfrastructure.assertConsistent(jdbc);
    }

    @Test
    void cancelBeforeItsPartialFillReleasesAfterTheFill() {
        ledger.freeze(8, ALICE, "USD", new BigDecimal("501.25"));

        listener.onOrderEvent(OrderEvents.canceled(8, ALICE, "BUY", "0.004"));

        assertThat(frozen(ALICE, "USD")).isEqualByComparingTo("501.25");

        listener.onOrderEvent(OrderEvents.fill(8, ALICE, "BUY", "CANCELED", "0.004", "50000", "0.004"));

        assertThat(available(ALICE, "USD")).isEqualByComparingTo("800");
        assertThat(frozen(ALICE, "USD")).isZero();
        assertThat(freeze(8)).containsEntry("status", "CLOSED");
        LedgerTestInfrastructure.assertConsistent(jdbc);
    }

    @Test
    void canceledAfterAPartialFillReleasesTheRest() {
        ledger.freeze(2, ALICE, "USD", new BigDecimal("501.25"));
        listener.onOrderEvent(OrderEvents.fill(2, ALICE, "BUY", "PARTIALLY_FILLED", "0.004", "50000", "0.004"));

        listener.onOrderEvent(OrderEvents.canceled(2, ALICE, "BUY", "0.004"));

        assertThat(available(ALICE, "USD")).isEqualByComparingTo("800");
        assertThat(frozen(ALICE, "USD")).isZero();
        assertThat(available(ALICE, "BTC")).isEqualByComparingTo("0.00399");
        assertThat((BigDecimal) freeze(2).get("released")).isEqualByComparingTo("301.25");
        assertThat(freeze(2)).containsEntry("status", "CLOSED");
        LedgerTestInfrastructure.assertConsistent(jdbc);
        // P6-T04: the release of the final order, by the listener; the fill itself is not audited.
        assertThat(AuditRecords.of(jdbc, "FREEZE", "2"))
                .filteredOn(e -> e.getAction().equals("FUNDS_RELEASE"))
                .singleElement()
                .satisfies(event -> {
                    assertThat(event.getActorId()).isEqualTo("system:ledger-order-events");
                    assertThat(event.getBefore()).contains("\"status\":\"ACTIVE\"");
                    assertThat(event.getAfter()).contains("\"status\":\"CLOSED\"", "\"released\":\"301.25");
                });
    }

    @Test
    void sellFillPaysTheFeeInTheQuoteAsset() {
        ledger.freeze(3, ALICE, "USD", new BigDecimal("501.25"));
        listener.onOrderEvent(OrderEvents.fill(3, ALICE, "BUY", "FILLED", "0.01", "50000", "0.01"));
        ledger.freeze(4, ALICE, "BTC", new BigDecimal("0.009975"));

        listener.onOrderEvent(OrderEvents.fill(4, ALICE, "SELL", "FILLED", "0.009975", "60000", "0.009975"));

        // Proceeds 598.5 less 0.25% (1.49625, rounded up to the cent: 1.50).
        assertThat(available(ALICE, "USD")).isEqualByComparingTo("1097.00");
        assertThat(available(ALICE, "BTC")).isZero();
        assertThat(frozen(ALICE, "BTC")).isZero();
        assertThat(platformFees("USD")).isEqualByComparingTo("1.50");
        assertThat(freeze(4)).containsEntry("status", "CLOSED");
        LedgerTestInfrastructure.assertConsistent(jdbc);
    }

    @Test
    void aRedeliveredFillIsBookedOnce() {
        ledger.freeze(5, ALICE, "USD", new BigDecimal("501.25"));
        OrderEvent fill = OrderEvents.fill(5, ALICE, "BUY", "PARTIALLY_FILLED", "0.004", "50000", "0.004");

        listener.onOrderEvent(fill);
        listener.onOrderEvent(fill);

        assertThat(frozen(ALICE, "USD")).isEqualByComparingTo("301.25");
        assertThat(available(ALICE, "BTC")).isEqualByComparingTo("0.00399");
        assertThat(entryTypes(5)).containsExactly("FREEZE", "TRADE", "FEE");
        LedgerTestInfrastructure.assertConsistent(jdbc);
    }

    @Test
    void acceptedOrdersChangeNothing() {
        ledger.freeze(6, ALICE, "USD", new BigDecimal("501.25"));
        long entries = count();

        listener.onOrderEvent(OrderEvents.accepted(6, ALICE, "BUY"));

        assertThat(count()).isEqualTo(entries);
        assertThat(frozen(ALICE, "USD")).isEqualByComparingTo("501.25");
        assertThat(jdbc.queryForObject("SELECT count(*) FROM consumed_event", Long.class))
                .isZero();
    }

    private BigDecimal available(String userId, String asset) {
        return balance(userId, asset, "available");
    }

    private BigDecimal frozen(String userId, String asset) {
        return balance(userId, asset, "frozen");
    }

    private BigDecimal balance(String userId, String asset, String column) {
        List<BigDecimal> values = jdbc.queryForList(
                "SELECT " + column + " FROM account_balance WHERE user_id = ? AND asset = ?",
                BigDecimal.class,
                userId,
                asset);
        return values.isEmpty() ? BigDecimal.ZERO : values.getFirst();
    }

    private BigDecimal platformFees(String asset) {
        return jdbc.queryForObject(
                "SELECT coalesce(sum(amount), 0) FROM ledger_entry WHERE user_id = '0' AND account_type = 'FEE'"
                        + " AND asset = ?",
                BigDecimal.class,
                asset);
    }

    private Map<String, Object> freeze(long orderId) {
        return jdbc.queryForMap("SELECT status, consumed, released FROM balance_freeze WHERE order_id = ?", orderId);
    }

    /** Entry types of the order's postings, one per posting, in order. */
    private List<String> entryTypes(long orderId) {
        return jdbc.queryForList("""
                SELECT entry_type FROM ledger_entry WHERE ref_type = 'ORDER' AND ref_id = ?
                GROUP BY tx_id, entry_type ORDER BY min(id)
                """, String.class, String.valueOf(orderId));
    }

    private long count() {
        return jdbc.queryForObject("SELECT count(*) FROM ledger_entry", Long.class);
    }
}
