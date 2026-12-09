package com.cryptotrading.ledger.reconcile;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.BDDMockito.given;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.jwt;

import com.cryptotrading.alpaca.client.AlpacaTradingApi;
import com.cryptotrading.alpaca.model.trading.Account;
import com.cryptotrading.alpaca.model.trading.Position;
import com.cryptotrading.events.audit.AuditEvent;
import com.cryptotrading.ledger.AuditRecords;
import com.cryptotrading.ledger.LedgerTestInfrastructure;
import com.cryptotrading.ledger.job.PlatformGaugesJob;
import com.cryptotrading.ledger.job.PlatformInitJob;
import com.cryptotrading.ledger.service.ProvisionService;
import com.jayway.jsonpath.JsonPath;
import io.micrometer.core.instrument.MeterRegistry;
import java.math.BigDecimal;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import net.javacrumbs.shedlock.core.LockConfiguration;
import net.javacrumbs.shedlock.core.LockProvider;
import net.javacrumbs.shedlock.core.SimpleLock;
import org.assertj.core.api.ThrowingConsumer;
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
 * Platform reconciliation (P4-T08, key scenario 6): invariant 4 against the Alpaca account (a Mockito mock of the
 * starter's client), one OPEN difference per asset, confirmation through the admin API, run records, the lock, and
 * the gauges.
 *
 * <p>Start: Alpaca 100,000 USD, 0.5 BTC, 5 ETH; PLATFORM initialized from it; alice opened (1,000 USD), so PLATFORM
 * holds 99,000 USD.
 */
@SpringBootTest
@AutoConfigureMockMvc
@TestPropertySource(locations = "classpath:no-nacos.properties")
class ReconcileIntegrationTest {

    @DynamicPropertySource
    static void infrastructure(DynamicPropertyRegistry registry) {
        LedgerTestInfrastructure.register(registry);
    }

    static final String ALICE = "a11ce000-0000-4000-8000-000000000001";
    static final String ADMIN = "ad300000-0000-4000-8000-000000000003";

    @MockitoBean
    AlpacaTradingApi alpaca;

    @MockitoBean
    JwtDecoder jwtDecoder;

    @Autowired
    MockMvcTester mvc;

    @Autowired
    PlatformInitJob platformInit;

    @Autowired
    ProvisionService provisions;

    @Autowired
    PlatformGaugesJob gauges;

    @Autowired
    MeterRegistry meters;

    @Autowired
    LockProvider lockProvider;

    @Autowired
    JdbcTemplate jdbc;

    final List<Position> positions = new ArrayList<>();

    @BeforeEach
    void ledgerMatchingAlpaca() {
        LedgerTestInfrastructure.truncate(jdbc);
        positions.clear();
        positions.add(position("BTCUSD", "0.5"));
        positions.add(position("ETHUSD", "5"));
        given(alpaca.listPositions()).willAnswer(invocation -> List.copyOf(positions));
        alpacaCash("100000");
        assertThat(platformInit.runOnce()).isPresent();
        provisions.provision(ALICE);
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

    static Position position(String symbol, String qty) {
        return new Position(
                "id-" + symbol,
                symbol,
                "CRYPTO",
                "crypto",
                new BigDecimal(qty),
                new BigDecimal(qty),
                "long",
                null,
                null,
                null,
                null,
                null);
    }

    static JwtRequestPostProcessor admin() {
        return jwt().jwt(token -> token.subject(ADMIN))
                .authorities(new SimpleGrantedAuthority("ROLE_USER"), new SimpleGrantedAuthority("ROLE_ADMIN"));
    }

    static JwtRequestPostProcessor user() {
        return jwt().jwt(token -> token.subject(ALICE)).authorities(new SimpleGrantedAuthority("ROLE_USER"));
    }

    static ThrowingConsumer<Object> decimal(String expected) {
        return actual -> assertThat(new BigDecimal(actual.toString())).isEqualByComparingTo(expected);
    }

    private MvcTestResult run(JwtRequestPostProcessor token) {
        return mvc.post().uri("/api/admin/reconcile/run").with(token).exchange();
    }

    private MvcTestResult run() {
        return run(admin());
    }

    private MvcTestResult confirm(long id, String body, JwtRequestPostProcessor token) {
        return mvc.post()
                .uri("/api/admin/reconcile-diffs/{id}/confirm", id)
                .with(token)
                .contentType(MediaType.APPLICATION_JSON)
                .content(body)
                .exchange();
    }

    private static long diffId(MvcTestResult run, int index) throws Exception {
        Number id = JsonPath.read(run.getResponse().getContentAsString(), "$.diffs[" + index + "].id");
        return id.longValue();
    }

    private List<Map<String, Object>> diffRows() {
        return jdbc.queryForList("SELECT * FROM reconcile_diff ORDER BY id");
    }

    private BigDecimal platformUsd() {
        return Objects.requireNonNull(jdbc.queryForObject(
                "SELECT available FROM account_balance WHERE user_id = '0' AND asset = 'USD'", BigDecimal.class));
    }

    private double runs(String result) {
        var counter = meters.find("ledger.reconcile.runs").tag("result", result).counter();
        return counter == null ? 0 : counter.count();
    }

    @Test
    void matchingLedgerRecordsAnOkRunAndNoDifference() {
        double ok = runs("ok");

        MvcTestResult result = run();

        assertThat(result).hasStatusOk();
        assertThat(result).bodyJson().extractingPath("$.result").isEqualTo("OK");
        assertThat(result).bodyJson().extractingPath("$.trigger").isEqualTo("MANUAL");
        assertThat(result).bodyJson().extractingPath("$.diffs").asArray().isEmpty();
        assertThat(diffRows()).isEmpty();
        assertThat(jdbc.queryForMap("SELECT trigger_type, triggered_by, result, diffs FROM reconcile_run"))
                .containsEntry("trigger_type", "MANUAL")
                .containsEntry("triggered_by", ADMIN)
                .containsEntry("result", "OK")
                .containsEntry("diffs", 0);
        assertThat(runs("ok") - ok).isEqualTo(1);

        MvcTestResult platform =
                mvc.get().uri("/api/admin/platform").with(admin()).exchange();
        assertThat(platform).bodyJson().extractingPath("$.reconcile.lastResult").isEqualTo("OK");
        assertThat(platform).bodyJson().extractingPath("$.reconcile.lastRunAt").isNotNull();
    }

    @Test
    void differenceIsKeptInOneOpenRowUntilItGoesAway() throws Exception {
        alpacaCash("100500");
        MvcTestResult first = run();
        assertThat(first).bodyJson().extractingPath("$.result").isEqualTo("DIFF");
        assertThat(first).bodyJson().extractingPath("$.diffs[0].asset").isEqualTo("USD");
        assertThat(first).bodyJson().extractingPath("$.diffs[0].diff").satisfies(decimal("500"));
        assertThat(first).bodyJson().extractingPath("$.diffs[0].localTotal").satisfies(decimal("100000"));
        long id = diffId(first, 0);
        Object detectedAt = diffRows().getFirst().get("detected_at");

        // Seen again with a new amount: the same row, latest totals, first detection kept.
        alpacaCash("100700");
        MvcTestResult second = run();
        assertThat(diffId(second, 0)).isEqualTo(id);
        assertThat(diffRows()).singleElement().satisfies(row -> {
            assertThat((BigDecimal) row.get("diff")).isEqualByComparingTo("700");
            assertThat(row.get("detected_at")).isEqualTo(detectedAt);
            assertThat(row.get("status")).isEqualTo("OPEN");
            assertThat((java.sql.Timestamp) row.get("last_seen_at")).isAfterOrEqualTo((java.sql.Timestamp) detectedAt);
        });

        // Within USD's tolerance (0.01): resolved without a posting.
        alpacaCash("100000.005");
        assertThat(run()).bodyJson().extractingPath("$.result").isEqualTo("OK");
        assertThat(diffRows()).singleElement().satisfies(row -> {
            assertThat(row.get("status")).isEqualTo("RESOLVED");
            assertThat(row.get("resolved_at")).isNotNull();
        });
        assertThat(jdbc.queryForObject("SELECT count(*) FROM ledger_entry WHERE entry_type = 'RECONCILE'", Long.class))
                .isZero();
        assertThat(jdbc.queryForList("SELECT result FROM reconcile_run ORDER BY id", String.class))
                .containsExactly("DIFF", "DIFF", "OK");
    }

    @Test
    void everyAssetOfBothSidesIsCompared() {
        // SOL only at Alpaca; ETH off by less than the crypto tolerance (0.000000001).
        positions.add(position("SOLUSD", "2"));
        positions.set(1, position("ETHUSD", "5.0000000001"));

        MvcTestResult result = run();

        assertThat(result)
                .bodyJson()
                .extractingPath("$.diffs[*].asset")
                .asArray()
                .containsExactly("SOL");
        assertThat(result).bodyJson().extractingPath("$.diffs[0].localTotal").satisfies(decimal("0"));
        assertThat(result).bodyJson().extractingPath("$.diffs[0].diff").satisfies(decimal("2"));
    }

    @Test
    void confirmedDifferenceIsBookedToPlatformAndTheNextRunIsClean() throws Exception {
        alpacaCash("99000");
        long id = diffId(run(), 0);

        MvcTestResult noReason = confirm(id, "{}", admin());
        assertThat(noReason).hasStatus(400);
        assertThat(noReason).bodyJson().extractingPath("$.code").isEqualTo("VALIDATION_FAILED");

        MvcTestResult confirmed = confirm(id, "{\"reason\":\"1,000 USD fee charged by the bank\"}", admin());
        assertThat(confirmed).hasStatusOk();
        assertThat(confirmed).bodyJson().extractingPath("$.status").isEqualTo("CONFIRMED");
        assertThat(confirmed).bodyJson().extractingPath("$.reason").isEqualTo("1,000 USD fee charged by the bank");
        assertThat(confirmed).bodyJson().extractingPath("$.confirmedBy").isEqualTo(ADMIN);
        assertThat(confirmed).bodyJson().extractingPath("$.confirmedAt").isNotNull();

        assertThat(platformUsd()).isEqualByComparingTo("98000");
        assertThat(jdbc.queryForList(
                        "SELECT account_type || ' ' || amount::numeric(20,2) FROM ledger_entry"
                                + " WHERE entry_type = 'RECONCILE' AND ref_type = 'RECONCILE_DIFF' AND ref_id = ?"
                                + " ORDER BY account_type",
                        String.class,
                        Long.toString(id)))
                .containsExactly("AVAILABLE -1000.00", "EXTERNAL 1000.00");

        // Twice: refused, nothing booked again; the identity holds.
        MvcTestResult again = confirm(id, "{\"reason\":\"again\"}", admin());
        assertThat(again).hasStatus(409);
        assertThat(again).bodyJson().extractingPath("$.code").isEqualTo("RECONCILE_DIFF_NOT_OPEN");
        assertThat(platformUsd()).isEqualByComparingTo("98000");
        assertThat(run()).bodyJson().extractingPath("$.result").isEqualTo("OK");

        MvcTestResult unknown = confirm(id + 100, "{\"reason\":\"x\"}", admin());
        assertThat(unknown).hasStatus(404);
        assertThat(unknown).bodyJson().extractingPath("$.code").isEqualTo("RECONCILE_DIFF_NOT_FOUND");

        // P6-T04: BALANCE_ADJUST of the admin with the reason; the second confirmation as a failure.
        List<AuditEvent> audit = AuditRecords.of(jdbc, "RECONCILE_DIFF", Long.toString(id));
        assertThat(audit)
                .extracting(e -> e.getAction() + ":" + e.getResult() + ":" + e.getErrorCode())
                .containsExactly("BALANCE_ADJUST:SUCCESS:null", "BALANCE_ADJUST:FAILURE:RECONCILE_DIFF_NOT_OPEN");
        assertThat(audit.get(0).getActorId()).isEqualTo(ADMIN);
        assertThat(audit.get(0).getReason()).isEqualTo("1,000 USD fee charged by the bank");
        assertThat(audit.get(0).getBefore()).contains("\"status\":\"OPEN\"", "\"available\":\"99000");
        assertThat(audit.get(0).getAfter()).contains("\"status\":\"CONFIRMED\"", "\"available\":\"98000");
    }

    @Test
    void negativeDifferenceLargerThanPlatformIsRefused() throws Exception {
        // Alpaca 999 USD: 99,001 less than the ledger, PLATFORM has 99,000 (alice's 1,000 is hers).
        alpacaCash("999");
        long id = diffId(run(), 0);

        MvcTestResult refused = confirm(id, "{\"reason\":\"withdrawal\"}", admin());

        assertThat(refused).hasStatus(409);
        assertThat(refused).bodyJson().extractingPath("$.code").isEqualTo("INSUFFICIENT_PLATFORM_FUNDS");
        assertThat(diffRows())
                .singleElement()
                .satisfies(row -> assertThat(row.get("status")).isEqualTo("OPEN"));
        assertThat(platformUsd()).isEqualByComparingTo("99000");
    }

    @Test
    void failingAlpacaIsRecordedAsAFailedRun() {
        double failed = runs("failed");
        given(alpaca.getAccount()).willThrow(new IllegalStateException("Alpaca is down"));

        MvcTestResult result = run();

        assertThat(result).hasStatusOk();
        assertThat(result).bodyJson().extractingPath("$.result").isEqualTo("FAILED");
        assertThat(result).bodyJson().extractingPath("$.error").asString().contains("Alpaca is down");
        assertThat(diffRows()).isEmpty();
        assertThat(runs("failed") - failed).isEqualTo(1);
        assertThat(mvc.get().uri("/api/admin/platform").with(admin()).exchange())
                .bodyJson()
                .extractingPath("$.reconcile.lastResult")
                .isEqualTo("FAILED");
    }

    @Test
    void onlyOneRunAtATime() {
        // Another instance holds the lock (taken through ShedLock itself: it compares lock times in its own way).
        SimpleLock held = lockProvider
                .lock(new LockConfiguration(Instant.now(), "platform-reconcile", Duration.ofMinutes(5), Duration.ZERO))
                .orElseThrow();
        try {
            MvcTestResult busy = run();
            assertThat(busy).hasStatus(409);
            assertThat(busy).bodyJson().extractingPath("$.code").isEqualTo("RECONCILE_RUNNING");
            assertThat(jdbc.queryForObject("SELECT count(*) FROM reconcile_run", Long.class))
                    .isZero();
        } finally {
            held.unlock();
        }
        assertThat(run()).hasStatusOk();
    }

    @Test
    void differencesAreListedForAdminsOnly() {
        alpacaCash("100500");
        positions.add(position("SOLUSD", "2"));
        run();
        alpacaCash("100000");
        run(); // USD resolved, SOL still open

        MvcTestResult all =
                mvc.get().uri("/api/admin/reconcile-diffs").with(admin()).exchange();
        assertThat(all).hasStatusOk();
        assertThat(all).bodyJson().extractingPath("$.total").isEqualTo(2);
        // Newest first: the run inserted SOL, then USD.
        assertThat(all).bodyJson().extractingPath("$.items[*].asset").asArray().containsExactly("USD", "SOL");
        assertThat(all).bodyJson().extractingPath("$.items[*].status").asArray().containsExactly("RESOLVED", "OPEN");
        MvcTestResult open = mvc.get()
                .uri("/api/admin/reconcile-diffs?status=OPEN&size=1")
                .with(admin())
                .exchange();
        assertThat(open).bodyJson().extractingPath("$.items[*].asset").asArray().containsExactly("SOL");
        assertThat(mvc.get()
                        .uri("/api/admin/reconcile-diffs?status=NOPE")
                        .with(admin())
                        .exchange())
                .hasStatus(400);

        assertThat(mvc.get().uri("/api/admin/reconcile-diffs").with(user()).exchange())
                .hasStatus(403);
        assertThat(run(user())).hasStatus(403);
        assertThat(confirm(1, "{\"reason\":\"x\"}", user())).hasStatus(403);
    }

    @Test
    void gaugesShowPlatformFundsAndOpenDifferences() {
        alpacaCash("100500");
        run();

        gauges.refresh();

        assertThat(meters.get("platform.funds.available")
                        .tag("asset", "USD")
                        .gauge()
                        .value())
                .isEqualTo(99000.0);
        assertThat(meters.get("platform.funds.available")
                        .tag("asset", "BTC")
                        .gauge()
                        .value())
                .isEqualTo(0.5);
        assertThat(meters.get("ledger.reconcile.diff.current").gauge().value()).isEqualTo(1.0);
        // Alice got the opening 1,000 USD; 99,000 USD open 99 more accounts.
        assertThat(meters.get("platform.funds.allocated")
                        .tag("asset", "USD")
                        .gauge()
                        .value())
                .isEqualTo(1000.0);
        assertThat(meters.get("platform.openings.left").gauge().value()).isEqualTo(99.0);
    }
}
