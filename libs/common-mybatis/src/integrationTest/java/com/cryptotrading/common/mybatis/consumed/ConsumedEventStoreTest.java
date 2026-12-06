package com.cryptotrading.common.mybatis.consumed;

import static org.assertj.core.api.Assertions.assertThat;

import com.baomidou.mybatisplus.test.autoconfigure.MybatisPlusTest;
import com.cryptotrading.common.mybatis.sample.SampleApplication;
import java.util.UUID;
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
 * consumed_event against real PostgreSQL (design.md 5.3.3). Not wrapped in the slice's rolled-back test
 * transaction: each case controls its own transactions, as a Kafka listener would.
 */
@MybatisPlusTest
@ContextConfiguration(classes = SampleApplication.class)
@AutoConfigureTestDatabase(replace = AutoConfigureTestDatabase.Replace.NONE)
@Transactional(propagation = Propagation.NOT_SUPPORTED)
@Testcontainers
class ConsumedEventStoreTest {

    @Container
    @ServiceConnection
    static final PostgreSQLContainer POSTGRES = new PostgreSQLContainer(
            DockerImageName.parse("timescale/timescaledb:2.32.1-pg18").asCompatibleSubstituteFor("postgres"));

    @Autowired
    ConsumedEventStore store;

    @Autowired
    JdbcTemplate jdbc;

    @Autowired
    PlatformTransactionManager transactionManager;

    @AfterEach
    void clean() {
        jdbc.update("DELETE FROM consumed_event");
    }

    private boolean inTransaction(String consumer, UUID eventId) {
        return Boolean.TRUE.equals(
                new TransactionTemplate(transactionManager).execute(status -> store.insertIfAbsent(consumer, eventId)));
    }

    @Test
    void firstMarkIsNewAndTheRepeatIsNot() {
        UUID eventId = UUID.randomUUID();

        assertThat(inTransaction("ledger-fills", eventId)).isTrue();
        assertThat(inTransaction("ledger-fills", eventId)).isFalse();
        // Another consumer of the same event keeps its own mark.
        assertThat(inTransaction("strategy-fills", eventId)).isTrue();

        assertThat(jdbc.queryForObject("SELECT count(*) FROM consumed_event", Long.class))
                .isEqualTo(2);
    }

    @Test
    void rollbackRemovesTheMarkSoTheEventIsHandledAgain() {
        UUID eventId = UUID.randomUUID();

        new TransactionTemplate(transactionManager).executeWithoutResult(status -> {
            assertThat(store.insertIfAbsent("ledger-fills", eventId)).isTrue();
            status.setRollbackOnly(); // the business change failed
        });

        assertThat(inTransaction("ledger-fills", eventId)).isTrue();
    }

    @Test
    void duplicateInTheSameTransactionKeepsTheTransactionUsable() {
        UUID eventId = UUID.randomUUID();

        Long rows = new TransactionTemplate(transactionManager).execute(status -> {
            store.insertIfAbsent("ledger-fills", eventId);
            assertThat(store.insertIfAbsent("ledger-fills", eventId)).isFalse();
            // ON CONFLICT DO NOTHING does not abort the PostgreSQL transaction.
            return jdbc.queryForObject("SELECT count(*) FROM consumed_event", Long.class);
        });

        assertThat(rows).isEqualTo(1);
    }
}
