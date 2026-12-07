package com.cryptotrading.ledger.controller;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.jwt;

import com.cryptotrading.alpaca.client.AlpacaTradingApi;
import com.cryptotrading.ledger.LedgerTestInfrastructure;
import com.cryptotrading.ledger.model.dto.Posting;
import com.cryptotrading.ledger.model.dto.PostingLeg;
import com.cryptotrading.ledger.model.dto.TradeSettlement;
import com.cryptotrading.ledger.model.enums.AccountType;
import com.cryptotrading.ledger.model.enums.EntryType;
import com.cryptotrading.ledger.model.enums.TradeSide;
import com.cryptotrading.ledger.service.LedgerService;
import com.cryptotrading.ledger.service.PostingService;
import com.cryptotrading.ledger.service.ProvisionService;
import java.math.BigDecimal;
import java.util.List;
import org.assertj.core.api.ThrowingConsumer;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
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
 * The query API (P4-T07) through the security filter chain: each user sees only their own balances and entries
 * (EXTERNAL legs hidden, newest first, paged), the platform view is for admins only.
 *
 * <p>Data: PLATFORM 2,500 USD; alice and bob opened (1,000 USD each); alice froze 100 USD; bob bought 0.001 BTC at
 * 100,000 with a freeze of 200 USD; one OPEN reconciliation diff.
 */
@SpringBootTest
@AutoConfigureMockMvc
@TestPropertySource(locations = "classpath:no-nacos.properties")
class QueryApiIntegrationTest {

    @DynamicPropertySource
    static void infrastructure(DynamicPropertyRegistry registry) {
        LedgerTestInfrastructure.register(registry);
    }

    static final String ALICE = "a11ce000-0000-4000-8000-000000000001";
    static final String BOB = "b0b00000-0000-4000-8000-000000000002";

    @MockitoBean
    AlpacaTradingApi alpaca;

    @MockitoBean
    JwtDecoder jwtDecoder;

    @Autowired
    MockMvcTester mvc;

    @Autowired
    PostingService postings;

    @Autowired
    ProvisionService provisions;

    @Autowired
    LedgerService ledger;

    @Autowired
    JdbcTemplate jdbc;

    @BeforeEach
    void data() {
        LedgerTestInfrastructure.truncate(jdbc);
        jdbc.execute("TRUNCATE reconcile_diff");
        postings.post(new Posting(
                EntryType.RECONCILE,
                "TEST",
                "fund",
                List.of(
                        new PostingLeg("0", "USD", AccountType.AVAILABLE, new BigDecimal("2500")),
                        new PostingLeg("0", "USD", AccountType.EXTERNAL, new BigDecimal("-2500")))));
        provisions.provision(ALICE);
        provisions.provision(BOB);
        ledger.freeze(1, ALICE, "USD", new BigDecimal("100"));
        ledger.freeze(2, BOB, "USD", new BigDecimal("200"));
        ledger.settleTrade(new TradeSettlement(
                2, BOB, TradeSide.BUY, "BTC", "USD", new BigDecimal("0.001"), new BigDecimal("100000")));
        jdbc.update("""
                INSERT INTO reconcile_diff (asset, local_total, remote_total, diff, detected_at, created_at,
                    created_by, updated_at, updated_by)
                VALUES ('USD', 2400, 2450, 50, now(), now(), 'test', now(), 'test')
                """);
    }

    static JwtRequestPostProcessor user(String id) {
        return jwt().jwt(token -> token.subject(id)).authorities(new SimpleGrantedAuthority("ROLE_USER"));
    }

    static JwtRequestPostProcessor admin() {
        return jwt().jwt(token -> token.subject("ad300000-0000-4000-8000-000000000003"))
                .authorities(new SimpleGrantedAuthority("ROLE_USER"), new SimpleGrantedAuthority("ROLE_ADMIN"));
    }

    /** Amounts are JSON strings with 18 decimals; compared as numbers. */
    static ThrowingConsumer<Object> decimal(String expected) {
        return actual -> assertThat(new BigDecimal(actual.toString())).isEqualByComparingTo(expected);
    }

    private MvcTestResult get(String uri, JwtRequestPostProcessor token) {
        return mvc.get().uri(uri).with(token).exchange();
    }

    @Test
    void balancesAreTheUsersOwn() {
        MvcTestResult alice = get("/api/balances", user(ALICE));

        assertThat(alice).hasStatusOk();
        assertThat(alice)
                .bodyJson()
                .extractingPath("$[*].asset")
                .asArray()
                .containsExactly("BTC", "DOGE", "ETH", "LTC", "SOL", "USD");
        assertThat(alice).bodyJson().extractingPath("$[5].available").satisfies(decimal("900"));
        assertThat(alice).bodyJson().extractingPath("$[5].frozen").satisfies(decimal("100"));

        MvcTestResult bob = get("/api/balances", user(BOB));
        assertThat(bob).bodyJson().extractingPath("$[0].available").satisfies(decimal("0.001"));
        assertThat(bob).bodyJson().extractingPath("$[5].available").satisfies(decimal("800"));
        assertThat(bob).bodyJson().extractingPath("$[5].frozen").satisfies(decimal("100"));

        // A user who never opened an account: nothing. A userId parameter is ignored: the token decides.
        assertThat(get("/api/balances", user("c0000000-0000-4000-8000-000000000004")))
                .bodyJson()
                .isEqualTo("[]");
        assertThat(get("/api/balances?userId=" + BOB, user(ALICE)))
                .bodyJson()
                .extractingPath("$[5].available")
                .satisfies(decimal("900"));
    }

    @Test
    void entriesAreTheUsersOwnNewestFirstWithoutExternalLegs() {
        MvcTestResult alice = get("/api/ledger/entries", user(ALICE));

        assertThat(alice).hasStatusOk();
        assertThat(alice).bodyJson().extractingPath("$.total").isEqualTo(3);
        assertThat(alice).bodyJson().extractingPath("$.page").isEqualTo(1);
        assertThat(alice).bodyJson().extractingPath("$.size").isEqualTo(20);
        assertThat(alice)
                .bodyJson()
                .extractingPath("$.items[*].entryType")
                .asArray()
                .containsExactly("FREEZE", "FREEZE", "ALLOCATE");
        assertThat(alice).bodyJson().extractingPath("$.items[2].amount").satisfies(decimal("1000"));
        assertThat(alice).bodyJson().extractingPath("$.items[2].refType").isEqualTo("PROVISION");

        // bob: ALLOCATE, FREEZE x2, TRADE (USD frozen -100, BTC available +0.001); his EXTERNAL legs are hidden.
        MvcTestResult bob = get("/api/ledger/entries", user(BOB));
        assertThat(bob).bodyJson().extractingPath("$.total").isEqualTo(5);
        assertThat(bob)
                .bodyJson()
                .extractingPath("$.items[*].accountType")
                .asArray()
                .doesNotContain("EXTERNAL");
        assertThat(jdbc.queryForObject(
                        "SELECT count(*) FROM ledger_entry WHERE user_id = ? AND account_type = 'EXTERNAL'",
                        Long.class,
                        BOB))
                .isEqualTo(2);
        assertThat(bob)
                .bodyJson()
                .extractingPath("$.items[*].txId")
                .asArray()
                .doesNotContainAnyElementsOf(jdbc.queryForList(
                        "SELECT tx_id::text FROM ledger_entry WHERE user_id = ?", String.class, ALICE));
    }

    @Test
    void entriesArePagedAndFilteredByAsset() {
        MvcTestResult first = get("/api/ledger/entries?size=2", user(BOB));
        assertThat(first).bodyJson().extractingPath("$.items").asArray().hasSize(2);
        assertThat(first).bodyJson().extractingPath("$.total").isEqualTo(5);

        MvcTestResult last = get("/api/ledger/entries?size=2&page=3", user(BOB));
        assertThat(last)
                .bodyJson()
                .extractingPath("$.items[*].entryType")
                .asArray()
                .containsExactly("ALLOCATE");
        assertThat(get("/api/ledger/entries?size=2&page=4", user(BOB)))
                .bodyJson()
                .extractingPath("$.items")
                .asArray()
                .isEmpty();

        MvcTestResult btc = get("/api/ledger/entries?asset=btc", user(BOB));
        assertThat(btc).bodyJson().extractingPath("$.total").isEqualTo(1);
        assertThat(btc).bodyJson().extractingPath("$.items[0].amount").satisfies(decimal("0.001"));
        assertThat(btc).bodyJson().extractingPath("$.items[0].entryType").isEqualTo("TRADE");
    }

    @Test
    void badPagingIsRejected() {
        for (String query : List.of("page=0", "size=0", "size=101", "asset=US%20D")) {
            MvcTestResult result = get("/api/ledger/entries?" + query, user(ALICE));
            assertThat(result).as(query).hasStatus(400);
            assertThat(result).bodyJson().extractingPath("$.code").isEqualTo("VALIDATION_FAILED");
        }
        assertThat(mvc.get().uri("/api/balances").exchange()).hasStatus(401);
    }

    @Test
    void platformViewIsForAdmins() {
        assertThat(get("/api/admin/platform", user(ALICE))).hasStatus(403);

        MvcTestResult platform = get("/api/admin/platform", admin());

        assertThat(platform).hasStatusOk();
        assertThat(platform)
                .bodyJson()
                .extractingPath("$.assets[*].asset")
                .asArray()
                .containsExactly("BTC", "DOGE", "ETH", "LTC", "SOL", "USD");
        // USD: PLATFORM 2,500 - 2 x 1,000; users hold alice 1,000 + bob 900 (100 went to the trade).
        assertThat(platform)
                .bodyJson()
                .extractingPath("$.assets[5].platformAvailable")
                .satisfies(decimal("500"));
        assertThat(platform).bodyJson().extractingPath("$.assets[5].allocated").satisfies(decimal("1900"));
        assertThat(platform).bodyJson().extractingPath("$.assets[5].users").isEqualTo(2);
        assertThat(platform).bodyJson().extractingPath("$.assets[0].allocated").satisfies(decimal("0.001"));
        assertThat(platform).bodyJson().extractingPath("$.assets[0].users").isEqualTo(1);
        // PLATFORM has no DOGE row: still 18 decimals, like every other amount.
        assertThat(platform)
                .bodyJson()
                .extractingPath("$.assets[1].platformAvailable")
                .isEqualTo("0.000000000000000000");
        assertThat(platform).bodyJson().extractingPath("$.provisionAmount").satisfies(decimal("1000"));
        assertThat(platform).bodyJson().extractingPath("$.openingsLeft").isEqualTo(0);
        assertThat(platform).bodyJson().extractingPath("$.reconcile.openDiffs").isEqualTo(1);
        assertThat(platform).bodyJson().extractingPath("$.reconcile.lastRunAt").isNull();
    }
}
