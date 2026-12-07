package com.cryptotrading.common.mybatis.outbox;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.baomidou.mybatisplus.test.autoconfigure.MybatisPlusTest;
import com.cryptotrading.common.mybatis.sample.SampleApplication;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.jdbc.test.autoconfigure.AutoConfigureTestDatabase;
import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.ContextConfiguration;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionTemplate;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.postgresql.PostgreSQLContainer;
import org.testcontainers.utility.DockerImageName;

/**
 * Table outbox against real PostgreSQL (P4-T01): writes only inside a transaction, claiming with SKIP LOCKED,
 * per-key order, retry delay, cleanup and stats. Each case controls its own transactions.
 */
@MybatisPlusTest
@ContextConfiguration(classes = SampleApplication.class)
@AutoConfigureTestDatabase(replace = AutoConfigureTestDatabase.Replace.NONE)
@Transactional(propagation = Propagation.NOT_SUPPORTED)
@Testcontainers
class OutboxStoreTest {

    @Container
    @ServiceConnection
    static final PostgreSQLContainer POSTGRES = new PostgreSQLContainer(
            DockerImageName.parse("timescale/timescaledb:2.32.1-pg18").asCompatibleSubstituteFor("postgres"));

    @Autowired
    OutboxStore store;

    @Autowired
    OutboxWriter writer;

    @Autowired
    JdbcTemplate jdbc;

    @Autowired
    PlatformTransactionManager transactionManager;

    @AfterEach
    void clean() {
        jdbc.update("DELETE FROM outbox");
    }

    private TransactionTemplate tx() {
        return new TransactionTemplate(transactionManager);
    }

    private static OutboxMessage message(String key, String text) {
        return new OutboxMessage(
                "ledger.events",
                key,
                "test.Text",
                text.getBytes(StandardCharsets.UTF_8),
                Map.of("traceparent", "00-0af7651916cd43dd8448eb211c80319c-b7ad6b7169203331-01"));
    }

    private void write(String key, String text) {
        tx().executeWithoutResult(status -> writer.write(message(key, text)));
    }

    private static List<String> texts(List<OutboxRecord> records) {
        return records.stream()
                .map(r -> new String(r.message().payload(), StandardCharsets.UTF_8))
                .toList();
    }

    @Test
    void writeOutsideATransactionIsRefused() {
        assertThatThrownBy(() -> writer.write(message("1", "a")))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("business transaction");
    }

    @Test
    void rolledBackWriteLeavesNothing() {
        tx().executeWithoutResult(status -> {
            writer.write(message("1", "a"));
            status.setRollbackOnly();
        });

        assertThat(jdbc.queryForObject("SELECT count(*) FROM outbox", Long.class))
                .isZero();
    }

    @Test
    void messageComesBackAsWritten() {
        write("42", "hello");

        List<OutboxRecord> claimed = tx().execute(status -> store.claim(10));

        assertThat(claimed).singleElement().satisfies(record -> {
            assertThat(record.message()).isEqualTo(message("42", "hello"));
            assertThat(record.attempts()).isZero();
        });
    }

    @Test
    void lockedRowsAreSkippedAndLaterMessagesOfTheirKeysWait() throws Exception {
        write("1", "a1");
        write("2", "b1");
        write("1", "a2");
        write("3", "c1");

        CountDownLatch claimed = new CountDownLatch(1);
        CountDownLatch release = new CountDownLatch(1);
        ExecutorService executor = Executors.newSingleThreadExecutor();
        try {
            // Instance A holds the first two messages.
            Future<List<OutboxRecord>> first = executor.submit(() -> tx().execute(status -> {
                List<OutboxRecord> batch = store.claim(2);
                claimed.countDown();
                await(release);
                return batch;
            }));
            assertThat(claimed.await(10, TimeUnit.SECONDS)).isTrue();

            // Instance B: a2 waits for a1 (held by A); c1 is free.
            List<OutboxRecord> second = tx().execute(status -> store.claim(10));
            assertThat(texts(second)).containsExactly("c1");

            release.countDown();
            assertThat(texts(first.get(10, TimeUnit.SECONDS))).containsExactly("a1", "b1");
        } finally {
            executor.shutdownNow();
        }
    }

    @Test
    void twoInstancesShareTheKeysAndEachTakesTheFollowersOfItsOwnKeys() throws Exception {
        for (String key : List.of("1", "2", "3", "4")) {
            write(key, key + "-a");
        }
        for (String key : List.of("1", "2", "3", "4")) {
            write(key, key + "-b");
        }

        CountDownLatch claimed = new CountDownLatch(1);
        CountDownLatch release = new CountDownLatch(1);
        ExecutorService executor = Executors.newSingleThreadExecutor();
        try {
            // Instance A: a batch of two takes the heads of keys 1 and 2.
            Future<List<OutboxRecord>> first = executor.submit(() -> tx().execute(status -> {
                List<OutboxRecord> batch = store.claim(2);
                claimed.countDown();
                await(release);
                return batch;
            }));
            assertThat(claimed.await(10, TimeUnit.SECONDS)).isTrue();

            // Instance B: keys 3 and 4, with their following messages; nothing of keys 1 and 2.
            List<OutboxRecord> second = tx().execute(status -> store.claim(10));
            assertThat(texts(second)).containsExactly("3-a", "4-a", "3-b", "4-b");

            release.countDown();
            assertThat(texts(first.get(10, TimeUnit.SECONDS))).containsExactly("1-a", "2-a");
        } finally {
            executor.shutdownNow();
        }
    }

    @Test
    void busyKeyFillsTheBatchInOrder() {
        for (int i = 1; i <= 5; i++) {
            write("1", "a" + i);
        }

        List<OutboxRecord> batch = tx().execute(status -> store.claim(3));

        assertThat(texts(batch)).containsExactly("a1", "a2", "a3");
    }

    @Test
    void sameKeyInOneBatchKeepsItsOrderAndSentMessagesAreNotClaimedAgain() {
        write("1", "a1");
        write("1", "a2");
        write("2", "b1");

        tx().executeWithoutResult(status -> {
            List<OutboxRecord> batch = store.claim(10);
            assertThat(texts(batch)).containsExactly("a1", "a2", "b1");
            store.markSent(batch.stream().map(OutboxRecord::id).toList());
        });

        List<OutboxRecord> again = tx().execute(status -> store.claim(10));
        assertThat(again).isEmpty();
        assertThat(jdbc.queryForObject(
                        "SELECT count(*) FROM outbox WHERE status = 'SENT' AND attempts = 1 AND sent_at IS NOT NULL",
                        Long.class))
                .isEqualTo(3);
    }

    @Test
    void failedMessageWaitsForItsRetryAndBlocksItsKey() {
        write("1", "a1");
        write("1", "a2");
        write("2", "b1");

        tx().executeWithoutResult(status -> {
            OutboxRecord a1 = store.claim(1).getFirst();
            store.markFailed(a1.id(), Duration.ofHours(1), "x".repeat(5000));
        });

        // a1 is not due, a2 must wait for it; b1 is unaffected.
        List<OutboxRecord> due = tx().execute(status -> store.claim(10));
        assertThat(texts(due)).containsExactly("b1");
        assertThat(jdbc.queryForObject("SELECT length(last_error) FROM outbox WHERE attempts = 1", Integer.class))
                .isEqualTo(OutboxStore.MAX_ERROR_LENGTH);

        // Due again: the retry comes back with its attempt count, a2 still waits behind it.
        jdbc.update("UPDATE outbox SET next_attempt_at = now() WHERE attempts = 1");
        List<OutboxRecord> retry = tx().execute(status -> store.claim(10));
        assertThat(texts(retry)).containsExactly("a1", "a2", "b1");
        assertThat(retry.getFirst().attempts()).isEqualTo(1);
    }

    @Test
    void statsCountPendingAndStuckMessages() {
        assertThat(store.stats(3)).isEqualTo(new OutboxStats(0, 0, Optional.empty()));

        write("1", "a1");
        write("2", "b1");
        jdbc.update("UPDATE outbox SET attempts = 3, created_at = now() - interval '1 minute'"
                + " WHERE id = (SELECT min(id) FROM outbox)");

        OutboxStats stats = store.stats(3);
        assertThat(stats.pending()).isEqualTo(2);
        assertThat(stats.stuck()).isEqualTo(1);
        assertThat(stats.oldestPendingAge())
                .hasValueSatisfying(age -> assertThat(age).isBetween(Duration.ofSeconds(59), Duration.ofSeconds(70)));
    }

    @Test
    void onlyOldSentMessagesAreDeleted() {
        write("1", "old");
        write("1", "recent");
        write("2", "pending");
        jdbc.update("UPDATE outbox SET status = 'SENT', sent_at = now() - interval '4 days' WHERE id ="
                + " (SELECT min(id) FROM outbox)");
        jdbc.update("UPDATE outbox SET status = 'SENT', sent_at = now() - interval '2 days' WHERE id ="
                + " (SELECT min(id) + 1 FROM outbox)");

        assertThat(store.deleteSent(Duration.ofDays(3), 100)).isEqualTo(1);
        assertThat(jdbc.queryForList("SELECT encode(payload, 'escape') FROM outbox ORDER BY id", String.class))
                .containsExactly("recent", "pending");
    }

    @Test
    void tableIsDetected() {
        assertThat(store.tableExists()).isTrue();
    }

    private static void await(CountDownLatch latch) {
        try {
            assertThat(latch.await(10, TimeUnit.SECONDS)).isTrue();
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException(e);
        }
    }
}
