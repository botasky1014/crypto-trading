package com.cryptotrading.common.leader;

/**
 * This instance became leader for {@code role}. Published synchronously on the election thread while the lock
 * is held: listeners start the leader's work (e.g. open the Alpaca stream) and return quickly. A listener that
 * throws gives the leadership up again (the event is followed by a {@link LeaderRevokedEvent}), so another
 * instance can try.
 *
 * @param epoch fencing epoch of this term, higher than every earlier term of the role
 */
public record LeaderGrantedEvent(String role, long epoch) {}
