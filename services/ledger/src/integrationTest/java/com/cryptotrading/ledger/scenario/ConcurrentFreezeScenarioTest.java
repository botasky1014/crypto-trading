package com.cryptotrading.ledger.scenario;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.jwt;

import com.cryptotrading.alpaca.client.AlpacaTradingApi;
import com.cryptotrading.ledger.LedgerTestInfrastructure;
import com.cryptotrading.ledger.model.dto.Posting;
import com.cryptotrading.ledger.model.dto.PostingLeg;
import com.cryptotrading.ledger.model.enums.AccountType;
import com.cryptotrading.ledger.model.enums.EntryType;
import com.cryptotrading.ledger.service.LedgerService;
import com.cryptotrading.ledger.service.PostingService;
import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.IntFunction;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.oauth2.jwt.JwtDecoder;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.context.TestPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.assertj.MockMvcTester;
import org.springframework.test.web.servlet.assertj.MvcTestResult;

/**
 * Key scenario 5, ledger side (design.md 13, P5-T10; split by service, decided 2026-12-08): 50 freezes of one user
 * at the same time through the internal API. The balance row lock serialises them: the available balance never goes
 * negative, no more is frozen than the user had, every request gets a definite answer (201 or 409
 * INSUFFICIENT_BALANCE) and the books stay balanced. The order side (50 concurrent orders) is order's
 * ConcurrentOrdersIntegrationTest.
 */
@SpringBootTest
@AutoConfigureMockMvc
@TestPropertySource(locations = "classpath:no-nacos.properties")
class ConcurrentFreezeScenarioTest {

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
    LedgerService ledger;

    @Autowired
    PostingService postings;

    @Autowired
    JdbcTemplate jdbc;

    static final String ALICE = "a11ce000-0000-4000-8000-000000000005";
    static final int REQUESTS = 50;

    @BeforeEach
    void aliceWith1000Usd() {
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
    void fiftyConcurrentFreezesNeverOverdrawTheBalance() throws Exception {
        // 50 x 30 USD = 1,500 against 1,000: exactly 33 fit (990), 17 are refused.
        List<MvcTestResult> results = concurrently(i -> freeze(100 + i, "30"));

        long frozen =
                results.stream().filter(r -> r.getResponse().getStatus() == 201).count();
        List<MvcTestResult> refused =
                results.stream().filter(r -> r.getResponse().getStatus() != 201).toList();
        assertThat(frozen).isEqualTo(33);
        assertThat(refused).hasSize(17).allSatisfy(r -> {
            assertThat(r).hasStatus(409);
            assertThat(r).bodyJson().extractingPath("$.code").isEqualTo("INSUFFICIENT_BALANCE");
        });
        assertThat(balance()).containsEntry("available", new BigDecimal("10.000000000000000000"));
        assertThat(balance()).containsEntry("frozen", new BigDecimal("990.000000000000000000"));
        assertThat(jdbc.queryForObject(
                        "SELECT count(*) FROM balance_freeze WHERE user_id = ? AND status = 'ACTIVE'",
                        Long.class,
                        ALICE))
                .isEqualTo(33);
        LedgerTestInfrastructure.assertConsistent(jdbc);
    }

    @Test
    void theBalanceStaysValidWhileFreezesAndReleasesRace() throws Exception {
        // Freezes of 25 orders and releases of the even ones, all at once, while a reader watches the balance.
        List<String> violations = new CopyOnWriteArrayList<>();
        AtomicBoolean running = new AtomicBoolean(true);
        Thread watcher = Thread.ofPlatform().start(() -> {
            while (running.get()) {
                Map<String, Object> row = balance();
                BigDecimal available = (BigDecimal) row.get("available");
                BigDecimal frozen = (BigDecimal) row.get("frozen");
                if (available.signum() < 0
                        || frozen.signum() < 0
                        || available.add(frozen).compareTo(new BigDecimal("1000")) != 0) {
                    violations.add(row.toString());
                }
            }
        });
        try {
            concurrently(i -> i < 25 ? freeze(200 + i, "45") : release(200 + (i - 25)));
            // A release that ran before its freeze found nothing (404) and the freeze stayed: release them all now.
            for (int i = 0; i < 25; i++) {
                release(200 + i);
            }
        } finally {
            running.set(false);
            watcher.join();
        }

        assertThat(violations).isEmpty();
        assertThat(balance()).containsEntry("available", new BigDecimal("1000.000000000000000000"));
        assertThat(balance()).containsEntry("frozen", new BigDecimal("0E-18"));
        LedgerTestInfrastructure.assertConsistent(jdbc);
    }

    @Test
    void concurrentRepeatsOfOneFreezeFreezeOnce() throws Exception {
        List<MvcTestResult> results = concurrently(i -> freeze(300, "250"));

        assertThat(results.stream().filter(r -> r.getResponse().getStatus() == 201))
                .hasSize(1);
        assertThat(results)
                .allSatisfy(r -> assertThat(r.getResponse().getStatus()).isIn(200, 201));
        assertThat(balance()).containsEntry("frozen", new BigDecimal("250.000000000000000000"));
        LedgerTestInfrastructure.assertConsistent(jdbc);
    }

    private List<MvcTestResult> concurrently(IntFunction<MvcTestResult> call) throws Exception {
        CountDownLatch start = new CountDownLatch(1);
        ExecutorService executor = Executors.newFixedThreadPool(REQUESTS);
        List<Future<MvcTestResult>> futures = new ArrayList<>();
        try {
            for (int i = 0; i < REQUESTS; i++) {
                int n = i;
                futures.add(executor.submit(() -> {
                    start.await();
                    return call.apply(n);
                }));
            }
            start.countDown();
            List<MvcTestResult> results = new ArrayList<>();
            for (Future<MvcTestResult> future : futures) {
                results.add(future.get());
            }
            return results;
        } finally {
            executor.shutdownNow();
        }
    }

    private MvcTestResult freeze(long orderId, String amount) {
        return mvc.post()
                .uri("/internal/freezes")
                .with(orderService())
                .contentType(MediaType.APPLICATION_JSON)
                .content("{\"orderId\":%d,\"userId\":\"%s\",\"asset\":\"USD\",\"amount\":\"%s\"}"
                        .formatted(orderId, ALICE, amount))
                .exchange();
    }

    private MvcTestResult release(long orderId) {
        return mvc.delete()
                .uri("/internal/freezes/{orderId}", orderId)
                .with(orderService())
                .exchange();
    }

    private static org.springframework.test.web.servlet.request.RequestPostProcessor orderService() {
        return jwt().jwt(token -> token.subject("service-account").claim("azp", "svc-order"))
                .authorities(new SimpleGrantedAuthority("SCOPE_internal.ledger"));
    }

    private Map<String, Object> balance() {
        return jdbc.queryForMap(
                "SELECT available, frozen FROM account_balance WHERE user_id = ? AND asset = 'USD'", ALICE);
    }
}
