package com.cryptotrading.ledger.controller;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.jwt;

import com.cryptotrading.alpaca.client.AlpacaTradingApi;
import com.cryptotrading.events.audit.AuditEvent;
import com.cryptotrading.ledger.AuditRecords;
import com.cryptotrading.ledger.LedgerTestInfrastructure;
import com.cryptotrading.ledger.model.dto.Posting;
import com.cryptotrading.ledger.model.dto.PostingLeg;
import com.cryptotrading.ledger.model.enums.AccountType;
import com.cryptotrading.ledger.model.enums.EntryType;
import com.cryptotrading.ledger.service.PostingService;
import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.Callable;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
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
 * ledger's internal API (P4-T04) through the real security filter chain: only tokens with scope internal.ledger get
 * in. Account opening (idempotent, concurrent, PLATFORM short of USD) and the freeze endpoints.
 */
@SpringBootTest
@AutoConfigureMockMvc
@TestPropertySource(locations = "classpath:no-nacos.properties")
class InternalApiIntegrationTest {

    @DynamicPropertySource
    static void infrastructure(DynamicPropertyRegistry registry) {
        LedgerTestInfrastructure.register(registry);
    }

    @MockitoBean
    AlpacaTradingApi alpaca;

    @MockitoBean
    JwtDecoder jwtDecoder;

    @Autowired
    MockMvcTester mvc;

    @Autowired
    PostingService postings;

    @Autowired
    JdbcTemplate jdbc;

    static final String ALICE = "a11ce000-0000-4000-8000-000000000001";

    /** A client_credentials token of svc-account / svc-order: scope internal.ledger. */
    static JwtRequestPostProcessor ledgerScope() {
        return jwt().jwt(token -> token.subject("service-account").claim("azp", "svc-account"))
                .authorities(new SimpleGrantedAuthority("SCOPE_internal.ledger"));
    }

    /** PLATFORM with 1,500 USD: room for one opening of 1,000. */
    @BeforeEach
    void platformWith1500Usd() {
        LedgerTestInfrastructure.truncate(jdbc);
        fundPlatform("1500");
    }

    private void fundPlatform(String usd) {
        postings.post(new Posting(
                EntryType.RECONCILE,
                "TEST",
                "fund",
                List.of(
                        new PostingLeg("0", "USD", AccountType.AVAILABLE, new BigDecimal(usd)),
                        new PostingLeg("0", "USD", AccountType.EXTERNAL, new BigDecimal(usd).negate()))));
    }

    private MvcTestResult provision(String userId) {
        return mvc.post()
                .uri("/internal/accounts/{userId}/provision", userId)
                .with(ledgerScope())
                .exchange();
    }

    private MvcTestResult freeze(String body) {
        return mvc.post()
                .uri("/internal/freezes")
                .with(ledgerScope())
                .contentType(MediaType.APPLICATION_JSON)
                .content(body)
                .exchange();
    }

    private BigDecimal usd(String userId) {
        return jdbc.queryForObject(
                "SELECT available FROM account_balance WHERE user_id = ? AND asset = 'USD'", BigDecimal.class, userId);
    }

    @Test
    void onlyTheLedgerScopeGetsIn() {
        // No token, a user's token (role user, no scope), another service's scope.
        assertThat(mvc.post().uri("/internal/accounts/{id}/provision", ALICE).exchange())
                .hasStatus(401);
        MvcTestResult asUser = mvc.post()
                .uri("/internal/accounts/{id}/provision", ALICE)
                .with(jwt().jwt(token -> token.subject(ALICE)).authorities(new SimpleGrantedAuthority("ROLE_USER")))
                .exchange();
        assertThat(asUser).hasStatus(403);
        assertThat(asUser).bodyJson().extractingPath("$.code").isEqualTo("FORBIDDEN");
        assertThat(mvc.delete()
                        .uri("/internal/freezes/1")
                        .with(jwt().authorities(new SimpleGrantedAuthority("SCOPE_internal.order")))
                        .exchange())
                .hasStatus(403);

        assertThat(jdbc.queryForObject("SELECT count(*) FROM account_balance WHERE user_id = ?", Long.class, ALICE))
                .isZero();
    }

    @Test
    void provisionAllocatesOnceAndThenReturnsTheBalances() {
        MvcTestResult first = provision(ALICE);

        assertThat(first).hasStatusOk();
        assertThat(first).bodyJson().extractingPath("$.fundingStatus").isEqualTo("FUNDED");
        assertThat(first).bodyJson().extractingPath("$.newlyFunded").isEqualTo(true);
        assertThat(first)
                .bodyJson()
                .extractingPath("$.balances[*].asset")
                .asArray()
                .containsExactly("BTC", "DOGE", "ETH", "LTC", "SOL", "USD");
        assertThat(first)
                .bodyJson()
                .extractingPath("$.balances[5].available")
                .asString()
                .satisfies(value -> assertThat(new BigDecimal(value)).isEqualByComparingTo("1000"));

        MvcTestResult again = provision(ALICE);
        assertThat(again).bodyJson().extractingPath("$.fundingStatus").isEqualTo("FUNDED");
        assertThat(again).bodyJson().extractingPath("$.newlyFunded").isEqualTo(false);
        assertThat(usd(ALICE)).isEqualByComparingTo("1000");
        assertThat(usd("0")).isEqualByComparingTo("500");
        // The posting is attributed to the provisioning.
        assertThat(jdbc.queryForObject(
                        "SELECT count(*) FROM ledger_entry WHERE entry_type = 'ALLOCATE' AND ref_type = 'PROVISION'"
                                + " AND ref_id = ? AND user_id = ?",
                        Long.class,
                        ALICE,
                        ALICE))
                .isEqualTo(1);
        // P6-T04: one FUNDS_ALLOCATE, by account's service client for alice; the repeat allocates and records nothing.
        assertThat(AuditRecords.of(jdbc, "BALANCE", ALICE)).singleElement().satisfies(event -> {
            assertThat(event.getAction()).isEqualTo("FUNDS_ALLOCATE");
            assertThat(event.getResult()).isEqualTo("SUCCESS");
            assertThat(event.getActorType()).isEqualTo("SYSTEM");
            assertThat(event.getActorId()).isEqualTo("system:svc-account");
            assertThat(event.getOnBehalfOf()).isEqualTo(ALICE);
            assertThat(event.getReason()).isEqualTo("account opening");
            assertThat(event.getBefore()).contains("{\"asset\":\"USD\",\"available\":\"0");
            assertThat(event.getAfter()).contains("{\"asset\":\"USD\",\"available\":\"1000");
        });
    }

    @Test
    void concurrentProvisionsOfOneUserAllocateOnce() throws Exception {
        int threads = 10;
        CountDownLatch start = new CountDownLatch(1);
        ExecutorService executor = Executors.newFixedThreadPool(threads);
        List<Future<Integer>> statuses = new ArrayList<>();
        try {
            for (int i = 0; i < threads; i++) {
                Callable<Integer> call = () -> {
                    start.await();
                    return provision(ALICE).getResponse().getStatus();
                };
                statuses.add(executor.submit(call));
            }
            start.countDown();
            for (Future<Integer> status : statuses) {
                assertThat(status.get()).isEqualTo(200);
            }
        } finally {
            executor.shutdownNow();
        }
        assertThat(usd(ALICE)).isEqualByComparingTo("1000");
        assertThat(usd("0")).isEqualByComparingTo("500");
    }

    @Test
    void platformShortOfUsdLeavesTheUserAtZeroUntilARetrySucceeds() {
        provision(ALICE);
        String bob = "b0b00000-0000-4000-8000-000000000002";

        MvcTestResult shortOfFunds = provision(bob);

        assertThat(shortOfFunds).hasStatusOk();
        assertThat(shortOfFunds).bodyJson().extractingPath("$.fundingStatus").isEqualTo("INSUFFICIENT_PLATFORM_FUNDS");
        assertThat(usd(bob)).isZero();
        assertThat(usd("0")).isEqualByComparingTo("500");
        // Nothing allocated, nothing audited here (account records ACCOUNT_PROVISION FAILURE).
        assertThat(AuditRecords.of(jdbc, "BALANCE", bob)).isEmpty();

        fundPlatform("600");
        assertThat(provision(bob)).bodyJson().extractingPath("$.fundingStatus").isEqualTo("FUNDED");
        assertThat(usd(bob)).isEqualByComparingTo("1000");
        assertThat(AuditRecords.of(jdbc, "BALANCE", bob))
                .extracting(e -> e.getAction() + ":" + e.getResult())
                .containsExactly("FUNDS_ALLOCATE:SUCCESS");
    }

    @Test
    void platformItselfCannotBeProvisioned() {
        MvcTestResult result = provision("0");

        assertThat(result).hasStatus(400);
        assertThat(result).bodyJson().extractingPath("$.code").isEqualTo("INVALID_ACCOUNT");
    }

    private MvcTestResult reset(String userId, String resetId) {
        return mvc.post()
                .uri("/internal/accounts/{userId}/reset", userId)
                .with(ledgerScope())
                .contentType(MediaType.APPLICATION_JSON)
                .content("{\"resetId\":\"" + resetId + "\"}")
                .exchange();
    }

    /** Moves an amount between the user and the outside world (a test stand-in for trading). */
    private void external(String userId, String asset, String amount) {
        postings.post(new Posting(
                EntryType.RECONCILE,
                "TEST",
                "external",
                List.of(
                        new PostingLeg(userId, asset, AccountType.AVAILABLE, new BigDecimal(amount)),
                        new PostingLeg(userId, asset, AccountType.EXTERNAL, new BigDecimal(amount).negate()))));
    }

    private BigDecimal available(String userId, String asset) {
        return jdbc.queryForObject(
                "SELECT available FROM account_balance WHERE user_id = ? AND asset = ?",
                BigDecimal.class,
                userId,
                asset);
    }

    @Test
    void resetMovesWhatIsLeftToPlatformAndAllocatesAgain() {
        provision(ALICE);
        external(ALICE, "BTC", "0.00001234");
        external(ALICE, "USD", "200");
        jdbc.execute("TRUNCATE audit_outbox");

        MvcTestResult first = reset(ALICE, "7");

        assertThat(first).hasStatusOk();
        assertThat(first).bodyJson().extractingPath("$.fundingStatus").isEqualTo("FUNDED");
        assertThat(available(ALICE, "USD")).isEqualByComparingTo("1000");
        assertThat(available(ALICE, "BTC")).isEqualByComparingTo("0");
        // PLATFORM: 1500 - 1000 (opening) + 1200 (reclaimed) - 1000 (allocated again); the BTC dust.
        assertThat(available("0", "USD")).isEqualByComparingTo("700");
        assertThat(available("0", "BTC")).isEqualByComparingTo("0.00001234");
        assertThat(jdbc.queryForList(
                        "SELECT DISTINCT entry_type FROM ledger_entry WHERE ref_type = 'RESET' AND ref_id = '7'",
                        String.class))
                .containsExactlyInAnyOrder("DUST", "RECLAIM", "ALLOCATE");
        assertThat(AuditRecords.of(jdbc, "BALANCE", ALICE))
                .extracting(e -> e.getAction() + ":" + e.getOnBehalfOf() + ":" + e.getReason())
                .containsExactly(
                        "FUNDS_DUST:" + ALICE + ":RESET:7",
                        "FUNDS_RECLAIM:" + ALICE + ":RESET:7",
                        "FUNDS_ALLOCATE:" + ALICE + ":account reset 7");

        Long entries = jdbc.queryForObject("SELECT count(*) FROM ledger_entry", Long.class);
        MvcTestResult again = reset(ALICE, "7");
        assertThat(again).bodyJson().extractingPath("$.fundingStatus").isEqualTo("FUNDED");
        assertThat(jdbc.queryForObject("SELECT count(*) FROM ledger_entry", Long.class))
                .isEqualTo(entries);
        assertThat(available(ALICE, "USD")).isEqualByComparingTo("1000");
        LedgerTestInfrastructure.assertConsistent(jdbc);

        assertThat(mvc.get()
                        .uri("/internal/accounts/{userId}/balances", ALICE)
                        .with(ledgerScope())
                        .exchange())
                .bodyJson()
                .extractingPath("$[*].asset")
                .asArray()
                .contains("BTC", "USD");
    }

    @Test
    void resetWaitsForFrozenBalances() {
        provision(ALICE);
        freeze("{\"orderId\": 77, \"userId\": \"" + ALICE + "\", \"asset\": \"USD\", \"amount\": \"10\"}");

        MvcTestResult response = reset(ALICE, "8");

        assertThat(response).hasStatus(409);
        assertThat(response).bodyJson().extractingPath("$.code").isEqualTo("RESET_NOT_READY");
        assertThat(available(ALICE, "USD")).isEqualByComparingTo("990");
    }

    @Test
    void resetWithPlatformShortOfUsdLeavesTheUserAtZero() {
        provision(ALICE);
        external(ALICE, "USD", "-900");

        MvcTestResult response = reset(ALICE, "9");

        // PLATFORM: 500 + 100 reclaimed = 600 < 1000.
        assertThat(response).bodyJson().extractingPath("$.fundingStatus").isEqualTo("INSUFFICIENT_PLATFORM_FUNDS");
        assertThat(available(ALICE, "USD")).isEqualByComparingTo("0");
        assertThat(available("0", "USD")).isEqualByComparingTo("600");
        assertThat(reset(ALICE, "9"))
                .bodyJson()
                .extractingPath("$.fundingStatus")
                .isEqualTo("INSUFFICIENT_PLATFORM_FUNDS");
        LedgerTestInfrastructure.assertConsistent(jdbc);
    }

    @Test
    void resetOfAnAccountNeverOpenedIsNotFound() {
        assertThat(reset(ALICE, "10"))
                .hasStatus(404)
                .bodyJson()
                .extractingPath("$.code")
                .isEqualTo("ACCOUNT_NOT_FOUND");
        assertThat(mvc.get()
                        .uri("/internal/accounts/{userId}/balances", ALICE)
                        .with(ledgerScope())
                        .exchange())
                .hasStatusOk()
                .bodyJson()
                .extractingPath("$")
                .asArray()
                .isEmpty();
    }

    @Test
    void freezeIsCreatedRepeatedAndReleased() {
        provision(ALICE);
        String body = """
                {"orderId": 42, "userId": "%s", "asset": "USD", "amount": "250.25"}
                """.formatted(ALICE);

        MvcTestResult created = freeze(body);
        assertThat(created).hasStatus(201);
        assertThat(created).bodyJson().extractingPath("$.created").isEqualTo(true);
        assertThat(created).bodyJson().extractingPath("$.amount").asString().startsWith("250.25");
        assertThat(freeze(body))
                .hasStatus(200)
                .bodyJson()
                .extractingPath("$.created")
                .isEqualTo(false);
        assertThat(usd(ALICE)).isEqualByComparingTo("749.75");

        MvcTestResult conflict = freeze(body.replace("250.25", "1"));
        assertThat(conflict).hasStatus(409);
        assertThat(conflict).bodyJson().extractingPath("$.code").isEqualTo("FREEZE_CONFLICT");
        MvcTestResult tooMuch = freeze("""
                {"orderId": 43, "userId": "%s", "asset": "USD", "amount": "750"}
                """.formatted(ALICE));
        assertThat(tooMuch).hasStatus(409);
        assertThat(tooMuch).bodyJson().extractingPath("$.code").isEqualTo("INSUFFICIENT_BALANCE");

        assertThat(mvc.delete().uri("/internal/freezes/42").with(ledgerScope()).exchange())
                .hasStatus(204);
        assertThat(mvc.delete().uri("/internal/freezes/42").with(ledgerScope()).exchange())
                .as("released already")
                .hasStatus(204);
        assertThat(usd(ALICE)).isEqualByComparingTo("1000");
        MvcTestResult unknown =
                mvc.delete().uri("/internal/freezes/999").with(ledgerScope()).exchange();
        assertThat(unknown).hasStatus(404);
        assertThat(unknown).bodyJson().extractingPath("$.code").isEqualTo("FREEZE_NOT_FOUND");

        // P6-T04: every freeze and release attempt, refused ones as FAILURE with their code.
        List<AuditEvent> order42 = AuditRecords.of(jdbc, "FREEZE", "42");
        assertThat(order42)
                .extracting(e -> e.getAction() + ":" + e.getResult() + ":" + e.getErrorCode())
                .containsExactly(
                        "FUNDS_FREEZE:SUCCESS:null",
                        "FUNDS_FREEZE:SUCCESS:null",
                        "FUNDS_FREEZE:FAILURE:FREEZE_CONFLICT",
                        "FUNDS_RELEASE:SUCCESS:null",
                        "FUNDS_RELEASE:SUCCESS:null");
        assertThat(order42.get(0).getBefore()).isNull();
        assertThat(order42.get(0).getOnBehalfOf()).isEqualTo(ALICE);
        assertThat(order42.get(0).getAfter()).contains("\"status\":\"ACTIVE\"", "\"available\":\"749.75");
        assertThat(order42.get(3).getAfter()).contains("\"status\":\"CLOSED\"", "\"available\":\"1000");
        assertThat(AuditRecords.of(jdbc, "FREEZE", "43"))
                .extracting(e -> e.getResult() + ":" + e.getErrorCode())
                .containsExactly("FAILURE:INSUFFICIENT_BALANCE");
        assertThat(AuditRecords.of(jdbc, "FREEZE", "999"))
                .extracting(e -> e.getAction() + ":" + e.getErrorCode())
                .containsExactly("FUNDS_RELEASE:FREEZE_NOT_FOUND");
    }

    @Test
    void invalidFreezeRequestsAreRejected() {
        assertThat(freeze("""
                        {"orderId": 44, "userId": "%s", "asset": "USD"}
                        """.formatted(ALICE))).hasStatus(400);
        assertThat(freeze("""
                        {"orderId": 44, "userId": "%s", "asset": "USD", "amount": "-1"}
                        """.formatted(ALICE))).hasStatus(400);
        MvcTestResult platform = freeze("""
                {"orderId": 44, "userId": "0", "asset": "USD", "amount": "1"}
                """);
        assertThat(platform).hasStatus(400);
        assertThat(platform).bodyJson().extractingPath("$.code").isEqualTo("INVALID_ACCOUNT");
    }
}
