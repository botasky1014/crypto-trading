package com.cryptotrading.ledger.scenario;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.BDDMockito.given;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.jwt;

import com.cryptotrading.alpaca.client.AlpacaTradingApi;
import com.cryptotrading.alpaca.model.trading.Account;
import com.cryptotrading.common.core.money.Decimals;
import com.cryptotrading.ledger.AuditRecords;
import com.cryptotrading.ledger.LedgerTestInfrastructure;
import com.cryptotrading.ledger.job.PlatformInitJob;
import com.jayway.jsonpath.JsonPath;
import java.math.BigDecimal;
import java.util.List;
import java.util.Objects;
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
 * Key scenario 6, account opening part (design.md 13, P4-T06): PLATFORM starts with 1,500 USD from the Alpaca
 * account; the first user is funded, the second gets nothing and is told PLATFORM is short; the admin's top-up fails
 * with 409; after cash arrives at Alpaca, the reconciliation finds the difference and the admin confirms it, the
 * top-up works.
 * Also the admin endpoint's own rules (role, reason, unknown user).
 */
@SpringBootTest
@AutoConfigureMockMvc
@TestPropertySource(locations = "classpath:no-nacos.properties")
class PlatformShortOfFundsScenarioTest {

    @DynamicPropertySource
    static void infrastructure(DynamicPropertyRegistry registry) {
        LedgerTestInfrastructure.register(registry);
    }

    static final String ALICE = "a11ce000-0000-4000-8000-000000000001";
    static final String BOB = "b0b00000-0000-4000-8000-000000000002";
    static final String ADMIN = "ad300000-0000-4000-8000-000000000003";

    /** Alpaca's account (a Mockito mock of the starter's client): its cash is what the test sets. */
    @MockitoBean
    AlpacaTradingApi alpaca;

    @MockitoBean
    JwtDecoder jwtDecoder;

    @Autowired
    MockMvcTester mvc;

    @Autowired
    PlatformInitJob platformInit;

    @Autowired
    JdbcTemplate jdbc;

    @BeforeEach
    void platformWith1500Usd() {
        LedgerTestInfrastructure.truncate(jdbc);
        alpacaCash("1500");
        given(alpaca.listPositions()).willReturn(List.of());
        assertThat(platformInit.runOnce()).isPresent();
    }

    private void alpacaCash(String cash) {
        BigDecimal value = new BigDecimal(cash);
        given(alpaca.getAccount())
                .willReturn(new Account(
                        "a3c1b0f4-5d8e-4b2a-9c6d-7e8f9a0b1c2d",
                        "PA3MOCK00001",
                        "ACTIVE",
                        "ACTIVE",
                        "USD",
                        value,
                        value,
                        value,
                        value,
                        value,
                        value,
                        false,
                        false,
                        null));
    }

    static JwtRequestPostProcessor admin() {
        return jwt().jwt(token -> token.subject(ADMIN))
                .authorities(new SimpleGrantedAuthority("ROLE_USER"), new SimpleGrantedAuthority("ROLE_ADMIN"));
    }

    private MvcTestResult provision(String userId) {
        return mvc.post()
                .uri("/internal/accounts/{userId}/provision", userId)
                .with(jwt().authorities(new SimpleGrantedAuthority("SCOPE_internal.ledger")))
                .exchange();
    }

    private MvcTestResult topUp(String userId, String body, JwtRequestPostProcessor token) {
        return mvc.post()
                .uri("/api/admin/users/{userId}/funds", userId)
                .with(token)
                .contentType(MediaType.APPLICATION_JSON)
                .content(body)
                .exchange();
    }

    private MvcTestResult topUp(String userId, String body) {
        return topUp(userId, body, admin());
    }

    private BigDecimal usd(String userId) {
        return Objects.requireNonNull(jdbc.queryForObject(
                "SELECT available FROM account_balance WHERE user_id = ? AND asset = 'USD'", BigDecimal.class, userId));
    }

    /** The reconciliation finds the USD difference; the admin confirms it with a reason (P4-T08). */
    private void reconcileUsd() throws Exception {
        MvcTestResult run =
                mvc.post().uri("/api/admin/reconcile/run").with(admin()).exchange();
        assertThat(run).hasStatusOk();
        assertThat(run).bodyJson().extractingPath("$.result").isEqualTo("DIFF");
        assertThat(run).bodyJson().extractingPath("$.diffs[0].asset").isEqualTo("USD");
        Number id = JsonPath.read(run.getResponse().getContentAsString(), "$.diffs[0].id");

        MvcTestResult confirmed = mvc.post()
                .uri("/api/admin/reconcile-diffs/{id}/confirm", id.longValue())
                .with(admin())
                .contentType(MediaType.APPLICATION_JSON)
                .content("{\"reason\":\"1,000 USD deposited at Alpaca\"}")
                .exchange();
        assertThat(confirmed).hasStatusOk();
        assertThat(confirmed).bodyJson().extractingPath("$.status").isEqualTo("CONFIRMED");
    }

    @Test
    void secondUserWaitsForPlatformFundsAndGetsThemFromTheAdmin() throws Exception {
        MvcTestResult alice = provision(ALICE);
        assertThat(alice).hasStatusOk();
        assertThat(alice).bodyJson().extractingPath("$.fundingStatus").isEqualTo("FUNDED");
        assertThat(usd(ALICE)).isEqualByComparingTo("1000");

        MvcTestResult bob = provision(BOB);
        assertThat(bob).hasStatusOk();
        assertThat(bob).bodyJson().extractingPath("$.fundingStatus").isEqualTo("INSUFFICIENT_PLATFORM_FUNDS");
        assertThat(usd(BOB)).isZero();
        assertThat(usd("0")).isEqualByComparingTo("500");

        // PLATFORM has 500: the top-up of 1,000 is refused and changes nothing.
        MvcTestResult refused = topUp(BOB, "{\"amount\":\"1000\",\"reason\":\"opening after shortage\"}");
        assertThat(refused).hasStatus(409);
        assertThat(refused).bodyJson().extractingPath("$.code").isEqualTo("INSUFFICIENT_PLATFORM_FUNDS");
        assertThat(usd(BOB)).isZero();
        assertThat(usd("0")).isEqualByComparingTo("500");
        // P6-T04: the refused top-up is a FAILURE record of the admin, with the reason.
        assertThat(AuditRecords.of(jdbc, "BALANCE", BOB)).singleElement().satisfies(event -> {
            assertThat(event.getAction()).isEqualTo("FUNDS_ALLOCATE");
            assertThat(event.getResult()).isEqualTo("FAILURE");
            assertThat(event.getErrorCode()).isEqualTo("INSUFFICIENT_PLATFORM_FUNDS");
            assertThat(event.getActorType()).isEqualTo("ADMIN");
            assertThat(event.getActorId()).isEqualTo(ADMIN);
            assertThat(event.getReason()).isEqualTo("opening after shortage");
        });

        // 1,000 USD deposited at Alpaca; the reconciliation books the difference to PLATFORM.
        alpacaCash("2500");
        reconcileUsd();
        assertThat(usd("0")).isEqualByComparingTo("1500");

        MvcTestResult granted = topUp(BOB, "{\"amount\":\"1000\",\"reason\":\"opening after shortage\"}");
        assertThat(granted).hasStatusOk();
        assertThat(granted).bodyJson().extractingPath("$.userId").isEqualTo(BOB);
        assertThat(granted)
                .bodyJson()
                .extractingPath("$.balances[?(@.asset == 'USD')].available")
                .asArray()
                .singleElement()
                .satisfies(available ->
                        assertThat(new BigDecimal(available.toString())).isEqualByComparingTo("1000"));
        assertThat(usd(BOB)).isEqualByComparingTo("1000");
        assertThat(usd("0")).isEqualByComparingTo("500");
        assertThat(AuditRecords.of(jdbc, "BALANCE", BOB)).hasSize(2).last().satisfies(event -> {
            assertThat(event.getAction()).isEqualTo("FUNDS_ALLOCATE");
            assertThat(event.getResult()).isEqualTo("SUCCESS");
            assertThat(event.getActorId()).isEqualTo(ADMIN);
            assertThat(event.getReason()).isEqualTo("opening after shortage");
            assertThat(event.getBefore()).contains("{\"asset\":\"USD\",\"available\":\"0");
            assertThat(event.getAfter()).contains("{\"asset\":\"USD\",\"available\":\"1000");
        });
        // The confirmed reconciliation difference in between (BALANCE_ADJUST).
        assertThat(AuditRecords.of(
                        jdbc,
                        "RECONCILE_DIFF",
                        jdbc.queryForObject("SELECT id::text FROM reconcile_diff", String.class)))
                .extracting(e -> e.getAction() + ":" + e.getResult())
                .containsExactly("BALANCE_ADJUST:SUCCESS");

        // The admin's posting: ALLOCATE, ref ADMIN / the admin's id, balanced, and its event for account.
        assertThat(jdbc.queryForList(
                        "SELECT user_id FROM ledger_entry WHERE entry_type = 'ALLOCATE' AND ref_type = 'ADMIN'"
                                + " AND ref_id = ? ORDER BY user_id",
                        String.class,
                        ADMIN))
                .containsExactly("0", BOB);
        assertThat(jdbc.queryForObject(
                        "SELECT sum(amount) FROM ledger_entry WHERE ref_type = 'ADMIN'", BigDecimal.class))
                .isZero();
        assertThat(LedgerTestInfrastructure.events(jdbc))
                .filteredOn(e -> BOB.equals(e.getUserId()) && "ALLOCATE".equals(e.getEntryType()))
                .singleElement()
                .satisfies(e -> {
                    assertThat(Decimals.eq(e.getAvailableDelta(), new BigDecimal("1000")))
                            .isTrue();
                    assertThat(e.getRefType()).isEqualTo("ADMIN");
                });

        // The ledger agrees with Alpaca again: every USD of every account is Alpaca's cash; a new run finds nothing.
        assertThat(jdbc.queryForObject(
                        "SELECT sum(available + frozen) FROM account_balance WHERE asset = 'USD'", BigDecimal.class))
                .isEqualByComparingTo("2500");
        assertThat(mvc.post().uri("/api/admin/reconcile/run").with(admin()).exchange())
                .bodyJson()
                .extractingPath("$.result")
                .isEqualTo("OK");
    }

    @Test
    void reasonAndAmountAreRequired() {
        provision(ALICE);

        MvcTestResult noReason = topUp(ALICE, "{\"amount\":\"100\"}");
        assertThat(noReason).hasStatus(400);
        assertThat(noReason).bodyJson().extractingPath("$.code").isEqualTo("VALIDATION_FAILED");
        assertThat(noReason).bodyJson().extractingPath("$.errors[0].field").isEqualTo("reason");

        assertThat(topUp(ALICE, "{\"amount\":\"100\",\"reason\":\"  \"}")).hasStatus(400);
        assertThat(topUp(ALICE, "{\"reason\":\"why\"}")).hasStatus(400);
        assertThat(topUp(ALICE, "{\"amount\":\"-1\",\"reason\":\"why\"}")).hasStatus(400);

        assertThat(usd(ALICE)).isEqualByComparingTo("1000");
    }

    @Test
    void onlyAdminsMayTopUpAndOnlyOpenedAccounts() {
        provision(ALICE);
        String body = "{\"amount\":\"100\",\"reason\":\"why\"}";

        assertThat(topUp(
                        ALICE,
                        body,
                        jwt().jwt(token -> token.subject(ALICE)).authorities(new SimpleGrantedAuthority("ROLE_USER"))))
                .hasStatus(403);
        assertThat(topUp(ALICE, body, jwt().authorities(new SimpleGrantedAuthority("SCOPE_internal.ledger"))))
                .hasStatus(403);

        MvcTestResult unknown = topUp(BOB, body);
        assertThat(unknown).hasStatus(404);
        assertThat(unknown).bodyJson().extractingPath("$.code").isEqualTo("ACCOUNT_NOT_FOUND");
        assertThat(jdbc.queryForObject("SELECT count(*) FROM account_balance WHERE user_id = ?", Long.class, BOB))
                .isZero();

        assertThat(topUp("0", body)).hasStatus(400);
        assertThat(usd(ALICE)).isEqualByComparingTo("1000");
    }
}
