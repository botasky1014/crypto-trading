package com.cryptotrading.common.leader;

import java.sql.Timestamp;
import java.time.Clock;
import java.util.Objects;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

/** Table {@code leader_epoch}: one row per role, the epoch grows by one with every election. */
public class LeaderEpochRepository {

    private final JdbcTemplate jdbc;
    private final TransactionTemplate transaction;
    private final Clock clock;

    public LeaderEpochRepository(JdbcTemplate jdbc, PlatformTransactionManager transactionManager, Clock clock) {
        this.jdbc = jdbc;
        this.transaction = new TransactionTemplate(transactionManager);
        this.clock = clock;
    }

    /** Takes the next epoch of {@code role} for {@code leaderId} (atomic: concurrent calls get distinct values). */
    public long next(String role, String leaderId) {
        Timestamp now = Timestamp.from(clock.instant());
        return Objects.requireNonNull(transaction.execute(status -> {
            jdbc.update(
                    "INSERT INTO leader_epoch (role, epoch, leader_id, granted_at) VALUES (?, 0, ?, ?)"
                            + " ON CONFLICT (role) DO NOTHING",
                    role,
                    leaderId,
                    now);
            return jdbc.queryForObject(
                    "UPDATE leader_epoch SET epoch = epoch + 1, leader_id = ?, granted_at = ? WHERE role = ?"
                            + " RETURNING epoch",
                    Long.class,
                    leaderId,
                    now,
                    role);
        }));
    }
}
