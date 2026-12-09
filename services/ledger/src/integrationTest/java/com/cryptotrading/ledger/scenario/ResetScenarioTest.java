package com.cryptotrading.ledger.scenario;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.BDDMockito.given;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.jwt;

import com.cryptotrading.alpaca.client.AlpacaTradingApi;
import com.cryptotrading.alpaca.model.trading.Account;
import com.cryptotrading.alpaca.model.trading.Position;
import com.cryptotrading.events.order.OrderEvent;
import com.cryptotrading.ledger.LedgerTestInfrastructure;
import com.cryptotrading.ledger.OrderEvents;
import com.cryptotrading.ledger.job.PlatformInitJob;
import com.cryptotrading.ledger.listener.OrderEventsListener;
import com.cryptotrading.ledger.model.dto.ReconcileRunView;
import com.cryptotrading.ledger.model.enums.ReconcileResult;
import com.cryptotrading.ledger.model.enums.ReconcileTrigger;
import com.cryptotrading.ledger.service.LedgerService;
import com.cryptotrading.ledger.service.ReconcileService;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.oauth2.jwt.JwtDecoder;
import org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.JwtRequestPostProcessor;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.context.TestPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.assertj.MockMvcTester;
import org.springframework.test.web.servlet.assertj.MvcTestResult;

/**
 * Key scenario 7, ledger part (design.md 13, P6-T08): a user who bought BTC and ETH is reset. The reset's sells
 * (source RESET) settle like any order; the ETH left below the minimum order size goes to PLATFORM as dust, the USD
 * goes back and the opening 1,000 USD is allocated again. Afterwards the ledger is consistent (invariants 1 and 3,
 * one BalanceChanged per change) and the reconciliation identity holds against Alpaca's account (invariant 4), whose
 * cash and positions the test computes on its own from the trades and Alpaca's fee rule (0.25 % of what is received,
 * rounded up to the asset's unit).
 * A repeated reset (account retries after a lost answer) changes nothing.
 *
 * <p>account's part (a crash after every step) is account's {@code ResetCrashScenarioTest}; order's rejection of a
 * resetting user is order's {@code OrderPlacementIntegrationTest}.
 */
@SpringBootTest
@AutoConfigureMockMvc
@TestPropertySource(locations = "classpath:no-nacos.properties")
class ResetScenarioTest {

    @DynamicPropertySource
    static void infrastructure(DynamicPropertyRegistry registry) {
        LedgerTestInfrastructure.register(registry);
    }

    static final String ALICE = "a11ce000-0000-4000-8000-000000000007";
    static final String PLATFORM = "0";
    static final BigDecimal ALPACA_START_CASH = new BigDecimal("10000");

    @MockitoBean
    AlpacaTradingApi alpaca;

    @MockitoBean
    JwtDecoder jwtDecoder;

    @Autowired
    MockMvcTester mvc;

    @Autowired
    PlatformInitJob platformInit;

    @Autowired
    OrderEventsListener listener;

    @Autowired
    LedgerService ledger;

    @Autowired
    ReconcileService reconcile;

    @Autowired
    JdbcTemplate jdbc;

    /** Alpaca's account as the trades change it. */
    BigDecimal alpacaCash = ALPACA_START_CASH;

    BigDecimal alpacaBtc = BigDecimal.ZERO;
    BigDecimal alpacaEth = BigDecimal.ZERO;

    @BeforeEach
    void platformAndAlice() {
        LedgerTestInfrastructure.truncate(jdbc);
        mirrorAlpaca();
        assertThat(platformInit.runOnce()).isPresent();
        assertThat(mvc.post()
                        .uri("/internal/accounts/{userId}/provision", ALICE)
                        .with(accountClient())
                        .exchange())
                .hasStatusOk();
    }

    @Test
    void resetSellsSettleTheDustGoesToPlatformAndTheBooksStillMatchAlpaca() {
        // Alice buys 0.01 BTC at 45,000 and 0.01 ETH at 3,000; the fee is taken from what she receives.
        trade(1, "BUY", "BTC/USD", "500", "0.01", "45000");
        trade(2, "BUY", "ETH/USD", "40", "0.01", "3000");
        assertThat(balance(ALICE, "BTC")).isEqualByComparingTo("0.009975");
        assertThat(balance(ALICE, "ETH")).isEqualByComparingTo("0.009975");
        assertThat(balance(ALICE, "USD")).isEqualByComparingTo("520");

        // The reset sells all the BTC and the ETH down to the pair's quantity increment that reaches the minimum
        // order size: 0.000075 ETH is left, below the minimum.
        trade(3, "SELL", "BTC/USD", "0.009975", "0.009975", "46000");
        trade(4, "SELL", "ETH/USD", "0.0099", "0.0099", "3100");
        BigDecimal usdBefore = balance(ALICE, "USD");
        // 520 + 458.85 - 1.15 + 30.69 - 0.08
        assertThat(usdBefore).isEqualByComparingTo("1008.31");
        assertThat(balance(ALICE, "ETH")).isEqualByComparingTo("0.000075");
        BigDecimal platformUsd = balance(PLATFORM, "USD");
        BigDecimal platformEth = balance(PLATFORM, "ETH");
        assertReconciled();

        assertThat(reset("11")).hasStatusOk();

        // The dust to PLATFORM, the USD back, the opening amount again.
        assertThat(balance(ALICE, "USD")).isEqualByComparingTo("1000");
        assertThat(balance(ALICE, "BTC")).isZero();
        assertThat(balance(ALICE, "ETH")).isZero();
        assertThat(balance(PLATFORM, "ETH")).isEqualByComparingTo(platformEth.add(new BigDecimal("0.000075")));
        assertThat(balance(PLATFORM, "USD"))
                .isEqualByComparingTo(platformUsd.add(usdBefore).subtract(new BigDecimal("1000")));
        assertThat(jdbc.queryForList("""
                        SELECT DISTINCT entry_type || ':' || asset FROM ledger_entry
                        WHERE ref_type = 'RESET' AND user_id = ?
                        """, String.class, ALICE))
                .containsExactlyInAnyOrder("DUST:ETH", "RECLAIM:USD", "ALLOCATE:USD");
        LedgerTestInfrastructure.assertConsistent(jdbc);
        assertReconciled();

        // account repeats the call after a lost answer: nothing more.
        long entries = jdbc.queryForObject("SELECT count(*) FROM ledger_entry", Long.class);
        assertThat(reset("11")).hasStatusOk();
        assertThat(jdbc.queryForObject("SELECT count(*) FROM ledger_entry", Long.class))
                .isEqualTo(entries);
        assertThat(balance(ALICE, "USD")).isEqualByComparingTo("1000");
        LedgerTestInfrastructure.assertConsistent(jdbc);
        assertReconciled();
    }

    /**
     * One order filled at once, as order and ledger see it: the freeze when it is placed, the OrderFilled event with
     * the final status (which also releases what is left of the freeze), and the same trade on Alpaca's account.
     */
    private void trade(long orderId, String side, String symbol, String freeze, String qty, String price) {
        String base = symbol.substring(0, symbol.indexOf('/'));
        boolean buy = side.equals("BUY");
        ledger.freeze(orderId, ALICE, buy ? "USD" : base, new BigDecimal(freeze));
        OrderEvent filled = OrderEvent.newBuilder(OrderEvents.fill(orderId, ALICE, side, "FILLED", qty, price, qty))
                .setSymbol(symbol)
                .setQty(new BigDecimal(qty))
                .setSource(buy ? "MANUAL" : "RESET")
                .build();
        listener.onOrderEvent(filled);

        BigDecimal amount = new BigDecimal(qty);
        BigDecimal notional = amount.multiply(new BigDecimal(price));
        if (buy) {
            alpacaCash = alpacaCash.subtract(notional);
            BigDecimal received = amount.subtract(fee(amount, "0.000000001"));
            if (base.equals("BTC")) {
                alpacaBtc = alpacaBtc.add(received);
            } else {
                alpacaEth = alpacaEth.add(received);
            }
        } else {
            alpacaCash = alpacaCash.add(notional.subtract(fee(notional, "0.01")));
            if (base.equals("BTC")) {
                alpacaBtc = alpacaBtc.subtract(amount);
            } else {
                alpacaEth = alpacaEth.subtract(amount);
            }
        }
        mirrorAlpaca();
    }

    /** Alpaca's fee: 0.25 % of what is received, rounded up to the asset's unit (cents for USD). */
    private static BigDecimal fee(BigDecimal received, String unit) {
        BigDecimal step = new BigDecimal(unit);
        return received.multiply(new BigDecimal("0.0025"))
                .divide(step, 0, RoundingMode.CEILING)
                .multiply(step);
    }

    /** Invariant 4: PLATFORM plus every user equals Alpaca's account, for every asset. */
    private void assertReconciled() {
        ReconcileRunView run = reconcile.run(ReconcileTrigger.MANUAL, "test");
        assertThat(run.diffs()).isEmpty();
        assertThat(run.result()).isEqualTo(ReconcileResult.OK);
    }

    private void mirrorAlpaca() {
        given(alpaca.getAccount())
                .willReturn(new Account(
                        "a3c1b0f4-5d8e-4b2a-9c6d-7e8f9a0b1c2d",
                        "PA3MOCK00001",
                        "ACTIVE",
                        "ACTIVE",
                        "USD",
                        alpacaCash,
                        alpacaCash,
                        alpacaCash,
                        alpacaCash,
                        alpacaCash,
                        alpacaCash,
                        false,
                        false,
                        null));
        List<Position> positions = new ArrayList<>();
        if (alpacaBtc.signum() != 0) {
            positions.add(position("BTCUSD", alpacaBtc));
        }
        if (alpacaEth.signum() != 0) {
            positions.add(position("ETHUSD", alpacaEth));
        }
        given(alpaca.listPositions()).willReturn(positions);
    }

    private static Position position(String symbol, BigDecimal qty) {
        return new Position("id-" + symbol, symbol, "CRYPTO", "crypto", qty, qty, "long", null, null, null, null, null);
    }

    private MvcTestResult reset(String resetId) {
        return mvc.post()
                .uri("/internal/accounts/{userId}/reset", ALICE)
                .with(accountClient())
                .contentType(MediaType.APPLICATION_JSON)
                .content("{\"resetId\":\"" + resetId + "\"}")
                .exchange();
    }

    private static JwtRequestPostProcessor accountClient() {
        return jwt().jwt(token -> token.subject("service-account").claim("azp", "svc-account"))
                .authorities(new SimpleGrantedAuthority("SCOPE_internal.ledger"));
    }

    private BigDecimal balance(String userId, String asset) {
        List<BigDecimal> rows = jdbc.queryForList(
                "SELECT available + frozen FROM account_balance WHERE user_id = ? AND asset = ?",
                BigDecimal.class,
                userId,
                asset);
        return rows.isEmpty() ? BigDecimal.ZERO : rows.getFirst();
    }
}
