package com.cryptotrading.alpaca.ratelimit;

import static org.assertj.core.api.Assertions.assertThat;

import com.cryptotrading.alpaca.config.AlpacaProperties;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.data.redis.connection.RedisStandaloneConfiguration;
import org.springframework.data.redis.connection.lettuce.LettuceConnectionFactory;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

/** The two-level token bucket against a real Redis (same image as the Compose `core` profile). */
@Testcontainers
class RedisAlpacaRateLimiterTest {

    @Container
    @SuppressWarnings("resource") // closed by the Testcontainers extension
    static final GenericContainer<?> REDIS = new GenericContainer<>("redis:8.8.4-alpine").withExposedPorts(6379);

    private static LettuceConnectionFactory connectionFactory;
    private static StringRedisTemplate redis;

    private final AlpacaProperties properties = new AlpacaProperties();
    private final SimpleMeterRegistry meters = new SimpleMeterRegistry();
    private RedisAlpacaRateLimiter limiter;

    @BeforeAll
    static void connect() {
        connectionFactory = new LettuceConnectionFactory(
                new RedisStandaloneConfiguration(REDIS.getHost(), REDIS.getMappedPort(6379)));
        connectionFactory.afterPropertiesSet();
        connectionFactory.start();
        redis = new StringRedisTemplate(connectionFactory);
    }

    @AfterAll
    static void disconnect() {
        connectionFactory.destroy();
    }

    @BeforeEach
    void setUp() {
        redis.execute(
                connection -> {
                    connection.serverCommands().flushAll();
                    return null;
                },
                true);
        // A long refill period: no noticeable refill while a test runs, so counts are exact.
        properties.getRateLimit().setRefillPeriod(Duration.ofHours(1));
        limiter = new RedisAlpacaRateLimiter(redis, properties, meters);
    }

    @Test
    void concurrentCallsNeverExceedTheCapacity() throws Exception {
        properties.getRateLimit().setGlobalCapacity(180);

        long allowed = runConcurrently(200, () -> limiter.tryAcquire(RateLimitPriority.ORDER));

        assertThat(allowed).isEqualTo(180);
        assertThat(rejectedCount("global", "order")).isEqualTo(20);
    }

    @Test
    void concurrentUserOrdersNeverExceedTheUserCapacity() throws Exception {
        long allowed = runConcurrently(200, () -> limiter.tryAcquireUserOrder("alice"));

        assertThat(allowed).isEqualTo(20);
        assertThat(rejectedCount("user", "order")).isEqualTo(180);
        // Only the allowed orders were charged to the global bucket.
        assertThat(globalTokens()).isBetween(160.0, 160.1);
    }

    @Test
    void oneUserExhaustingTheirBucketDoesNotAffectOthers() {
        for (int i = 0; i < 20; i++) {
            assertThat(limiter.tryAcquireUserOrder("alice").allowed()).isTrue();
        }

        RateLimitDecision alice = limiter.tryAcquireUserOrder("alice");
        assertThat(alice.allowed()).isFalse();
        assertThat(alice.rejectedBy()).isEqualTo(RateLimitBucket.USER);
        // 1 token at 20 per hour.
        assertThat(alice.retryAfter()).isBetween(Duration.ofSeconds(170), Duration.ofSeconds(180));

        assertThat(limiter.tryAcquireUserOrder("bob").allowed()).isTrue();
        assertThat(limiter.tryAcquire(RateLimitPriority.SYSTEM_QUERY).allowed()).isTrue();
    }

    @Test
    void userOrderRejectedByTheGlobalBucketChargesNothing() {
        properties.getRateLimit().setGlobalCapacity(3);
        for (int i = 0; i < 3; i++) {
            assertThat(limiter.tryAcquire(RateLimitPriority.ORDER).allowed()).isTrue();
        }

        RateLimitDecision decision = limiter.tryAcquireUserOrder("alice");

        assertThat(decision.allowed()).isFalse();
        assertThat(decision.rejectedBy()).isEqualTo(RateLimitBucket.GLOBAL);
        assertThat(redis.hasKey(RedisAlpacaRateLimiter.USER_KEY_PREFIX + "alice"))
                .isFalse();
    }

    @Test
    void userOrderRejectedByTheUserBucketDoesNotChargeTheGlobalBucket() {
        properties.getRateLimit().setUserCapacity(1);
        assertThat(limiter.tryAcquireUserOrder("alice").allowed()).isTrue();
        double before = globalTokens();

        assertThat(limiter.tryAcquireUserOrder("alice").rejectedBy()).isEqualTo(RateLimitBucket.USER);

        assertThat(globalTokens()).isBetween(before, before + 0.1);
    }

    @Test
    void lowPrioritiesStopAtTheirShareWhileOrdersGoOn() {
        properties.getRateLimit().setGlobalCapacity(100);
        // 100 -> 50 tokens left: background still allowed at exactly 50%.
        take(RateLimitPriority.ORDER, 50);
        assertThat(limiter.tryAcquire(RateLimitPriority.BACKGROUND).allowed()).isTrue();

        // 49 left: below 50% background stops, system queries go on.
        RateLimitDecision background = limiter.tryAcquire(RateLimitPriority.BACKGROUND);
        assertThat(background.allowed()).isFalse();
        assertThat(background.rejectedBy()).isEqualTo(RateLimitBucket.GLOBAL);
        assertThat(limiter.tryAcquire(RateLimitPriority.SYSTEM_QUERY).allowed()).isTrue();

        // 48 -> 30 left: system queries allowed at exactly 30%, then stop below it.
        take(RateLimitPriority.ORDER, 18);
        assertThat(limiter.tryAcquire(RateLimitPriority.SYSTEM_QUERY).allowed()).isTrue();
        assertThat(limiter.tryAcquire(RateLimitPriority.SYSTEM_QUERY).allowed()).isFalse();

        // Orders and user orders may use every remaining token.
        take(RateLimitPriority.ORDER, 28);
        assertThat(limiter.tryAcquireUserOrder("alice").allowed()).isTrue();
        assertThat(limiter.tryAcquire(RateLimitPriority.ORDER).allowed()).isFalse();

        assertThat(rejectedCount("global", "background")).isEqualTo(1);
        assertThat(rejectedCount("global", "system_query")).isEqualTo(1);
        assertThat(rejectedCount("global", "order")).isEqualTo(1);
    }

    @Test
    void after429EverythingIsRejectedForTenSeconds() {
        properties.getRateLimit().setRefillPeriod(Duration.ofMinutes(1));
        assertThat(properties.getRateLimit().getFreezeAfterRateLimited()).isEqualTo(Duration.ofSeconds(10));

        limiter.onRateLimited();

        // Retry = 10 s freeze + refilling the empty bucket (180 per minute) up to what the call needs:
        // 1 token for orders, 30% (54) for system queries, 50% (90) for background work.
        assertRejectedByGlobal(limiter.tryAcquire(RateLimitPriority.ORDER), 10_000, 10_400);
        assertRejectedByGlobal(limiter.tryAcquireUserOrder("alice"), 10_000, 10_400);
        assertRejectedByGlobal(limiter.tryAcquire(RateLimitPriority.SYSTEM_QUERY), 27_500, 28_000);
        assertRejectedByGlobal(limiter.tryAcquire(RateLimitPriority.BACKGROUND), 39_500, 40_000);
        assertThat(redis.getExpire(RedisAlpacaRateLimiter.GLOBAL_KEY)).isGreaterThan(10);
    }

    @Test
    void afterTheFreezeTheBucketRefillsFromEmpty() throws InterruptedException {
        properties.getRateLimit().setGlobalCapacity(600);
        properties.getRateLimit().setRefillPeriod(Duration.ofMinutes(1));
        properties.getRateLimit().setFreezeAfterRateLimited(Duration.ofSeconds(1));

        limiter.onRateLimited();
        RateLimitDecision frozen = limiter.tryAcquire(RateLimitPriority.ORDER);
        assertThat(frozen.allowed()).isFalse();
        assertThat(frozen.retryAfter()).isBetween(Duration.ofMillis(900), Duration.ofMillis(1_100));

        Thread.sleep(1_500);
        // 10 tokens per second, refilling since the freeze ended about 0.5 s ago.
        assertThat(limiter.tryAcquire(RateLimitPriority.ORDER).allowed()).isTrue();
        assertThat(globalTokens()).isBetween(2.0, 8.0);
    }

    @Test
    void bucketsRefillAndExpire() throws InterruptedException {
        properties.getRateLimit().setUserCapacity(2);
        properties.getRateLimit().setRefillPeriod(Duration.ofSeconds(2));
        limiter.tryAcquireUserOrder("alice");
        limiter.tryAcquireUserOrder("alice");
        assertThat(limiter.tryAcquireUserOrder("alice").allowed()).isFalse();

        Thread.sleep(1_100);

        assertThat(limiter.tryAcquireUserOrder("alice").allowed()).isTrue();
        long ttl = redis.getExpire(RedisAlpacaRateLimiter.USER_KEY_PREFIX + "alice");
        assertThat(ttl).isBetween(1L, 4L);
    }

    /** Settings are read on every call: a refreshed refill rate applies to the next request. */
    @Test
    void refreshedSettingsApplyImmediately() throws InterruptedException {
        properties.getRateLimit().setUserCapacity(1);
        limiter.tryAcquireUserOrder("alice");
        assertThat(limiter.tryAcquireUserOrder("alice").allowed()).isFalse();

        // From 1 per hour to 5 per 0.5 s: 2 tokens after 200 ms.
        properties.getRateLimit().setUserCapacity(5);
        properties.getRateLimit().setRefillPeriod(Duration.ofMillis(500));
        Thread.sleep(200);

        assertThat(limiter.tryAcquireUserOrder("alice").allowed()).isTrue();
    }

    private static void assertRejectedByGlobal(RateLimitDecision decision, long minMillis, long maxMillis) {
        assertThat(decision.allowed()).isFalse();
        assertThat(decision.rejectedBy()).isEqualTo(RateLimitBucket.GLOBAL);
        assertThat(decision.retryAfter()).isBetween(Duration.ofMillis(minMillis), Duration.ofMillis(maxMillis));
    }

    private void take(RateLimitPriority priority, int count) {
        for (int i = 0; i < count; i++) {
            assertThat(limiter.tryAcquire(priority).allowed()).isTrue();
        }
    }

    private long runConcurrently(int calls, java.util.concurrent.Callable<RateLimitDecision> call) throws Exception {
        CountDownLatch start = new CountDownLatch(1);
        List<Future<RateLimitDecision>> results = new ArrayList<>();
        try (ExecutorService executor = Executors.newVirtualThreadPerTaskExecutor()) {
            for (int i = 0; i < calls; i++) {
                results.add(executor.submit(() -> {
                    start.await();
                    return call.call();
                }));
            }
            start.countDown();
            long allowed = 0;
            for (Future<RateLimitDecision> result : results) {
                if (result.get().allowed()) {
                    allowed++;
                }
            }
            return allowed;
        }
    }

    private double globalTokens() {
        Object tokens = redis.opsForHash().get(RedisAlpacaRateLimiter.GLOBAL_KEY, "tokens");
        return Double.parseDouble(String.valueOf(tokens));
    }

    private double rejectedCount(String bucket, String priority) {
        var counter = meters.find("alpaca.ratelimit.rejected")
                .tag("bucket", bucket)
                .tag("priority", priority)
                .counter();
        return counter == null ? 0 : counter.count();
    }
}
