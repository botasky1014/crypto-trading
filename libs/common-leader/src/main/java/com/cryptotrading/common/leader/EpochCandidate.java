package com.cryptotrading.common.leader;

import org.springframework.integration.leader.AbstractCandidate;
import org.springframework.integration.leader.Context;

/**
 * The candidate of the JDBC election: on election begins a term ({@link LeaderTerms}: next epoch, then {@link
 * LeaderGrantedEvent}); on loss ends it ({@link LeaderRevokedEvent}, once). Called on the election thread of Spring
 * Integration's {@code LockRegistryLeaderInitiator}; an exception in {@link #onGranted} makes it release the lock and
 * call {@link #onRevoked}.
 */
class EpochCandidate extends AbstractCandidate {

    private final LeaderTerms terms;

    EpochCandidate(LeaderIdentity identity, LeaderTerms terms) {
        super(identity.clientId(), terms.role());
        this.terms = terms;
    }

    @Override
    public void onGranted(Context context) {
        terms.begin();
    }

    @Override
    public void onRevoked(Context context) {
        revoke();
    }

    /** Ends the current term, if any, and tells the listeners; safe to call more than once. */
    void revoke() {
        terms.end();
    }
}
