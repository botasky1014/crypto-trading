package com.cryptotrading.common.leader;

/**
 * This instance is no longer leader for {@code role}: the lock was lost (e.g. the database was unreachable
 * longer than the lock TTL) or the service is shutting down. Listeners stop the leader's work. On a graceful
 * shutdown the event comes before the lock is released, so the next leader starts after this one stopped.
 *
 * @param epoch the epoch of the term that ended
 */
public record LeaderRevokedEvent(String role, long epoch) {}
