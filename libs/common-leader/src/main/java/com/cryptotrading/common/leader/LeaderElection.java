package com.cryptotrading.common.leader;

import java.time.Duration;
import java.time.Instant;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.context.SmartLifecycle;
import org.springframework.core.task.SimpleAsyncTaskExecutor;
import org.springframework.integration.jdbc.lock.DefaultLockRepository;
import org.springframework.integration.jdbc.lock.JdbcLockRegistry;
import org.springframework.integration.support.leader.LockRegistryLeaderInitiator;

/**
 * Runs the election for one role (design.md 5.2.2): Spring Integration's {@link LockRegistryLeaderInitiator}
 * over a {@link JdbcLockRegistry} (table {@code INT_LOCK}).
 *
 * <p>Graceful handover: on shutdown the leader first ends its term ({@link LeaderRevokedEvent}, so its work
 * stops), then stops the initiator and deletes its lock row, so another instance takes over at its next try
 * instead of after the lock TTL. Spring Integration on its own releases the lock first and tells the candidate
 * afterwards, which would let the next leader start while this one still works. A crashed leader's lock expires
 * after {@code lockTtl}.
 *
 * <p>Started last and stopped first among the lifecycle beans (phase {@link SmartLifecycle#DEFAULT_PHASE}).
 */
public class LeaderElection implements SmartLifecycle {

    private static final Logger log = LoggerFactory.getLogger(LeaderElection.class);

    private final LockRegistryLeaderInitiator initiator;
    private final EpochCandidate candidate;
    private final DefaultLockRepository lockRepository;
    private final Duration stopTimeout;

    LeaderElection(EpochCandidate candidate, DefaultLockRepository lockRepository, LeaderProperties properties) {
        this.candidate = candidate;
        this.lockRepository = lockRepository;
        JdbcLockRegistry registry = new JdbcLockRegistry(lockRepository, properties.lockTtl());
        registry.setIdleBetweenTries(properties.retryInterval());
        this.initiator = new LockRegistryLeaderInitiator(registry, candidate);
        initiator.setHeartBeatMillis(properties.heartbeat().toMillis());
        initiator.setBusyWaitMillis(properties.retryInterval().toMillis());
        initiator.setTaskExecutor(new SimpleAsyncTaskExecutor("leader-" + candidate.getRole() + "-"));
        initiator.setAutoStartup(false);
        this.stopTimeout =
                properties.heartbeat().plus(properties.retryInterval()).plusSeconds(1);
    }

    @Override
    public void start() {
        log.info("Joining the leader election for {}", candidate.getRole());
        initiator.start();
    }

    @Override
    public void stop() {
        // 1. Stop the leader's work while the lock is still held.
        candidate.revoke();
        // 2. Stop the election thread; it unlocks on its way out.
        initiator.stop();
        Instant deadline = Instant.now().plus(stopTimeout);
        while (initiator.getContext().isLeader() && Instant.now().isBefore(deadline)) {
            Thread.onSpinWait();
        }
        // 3. Delete this instance's lock rows in any case (also if the thread had not finished unlocking).
        try {
            lockRepository.close();
        } catch (RuntimeException e) {
            log.warn("Could not release the leader lock of {}; it expires after the lock TTL", candidate.getRole(), e);
        }
    }

    @Override
    public boolean isRunning() {
        return initiator.isRunning();
    }

    /** Gives the leadership up and joins the election again (operations, tests). */
    public void yieldLeadership() {
        initiator.getContext().yield();
    }
}
