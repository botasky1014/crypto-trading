package com.cryptotrading.common.leader;

import java.util.OptionalLong;
import java.util.concurrent.atomic.AtomicLong;

/**
 * Whether this instance currently leads its role, and the epoch of its term. The switch for code that must
 * only run on the leader (see also {@link LeaderOnly}); senders put {@link #epoch()} into the {@code
 * x-leader-epoch} header.
 */
public class LeaderState {

    private static final long NOT_LEADER = -1;

    private final String role;
    private final AtomicLong epoch = new AtomicLong(NOT_LEADER);

    public LeaderState(String role) {
        this.role = role;
    }

    public String role() {
        return role;
    }

    public boolean isLeader() {
        return epoch.get() != NOT_LEADER;
    }

    /** Epoch of the current term; empty when not leader. */
    public OptionalLong epoch() {
        long current = epoch.get();
        return current == NOT_LEADER ? OptionalLong.empty() : OptionalLong.of(current);
    }

    void grant(long newEpoch) {
        epoch.set(newEpoch);
    }

    /**
     * Ends the term.
     *
     * @return the epoch of the term that ended, empty when this instance was not leader
     */
    OptionalLong revoke() {
        long previous = epoch.getAndSet(NOT_LEADER);
        return previous == NOT_LEADER ? OptionalLong.empty() : OptionalLong.of(previous);
    }

    @Override
    public String toString() {
        return "LeaderState{role=" + role + ", epoch=" + (isLeader() ? epoch.get() : "-") + "}";
    }
}
