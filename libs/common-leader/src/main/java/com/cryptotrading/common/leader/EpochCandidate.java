package com.cryptotrading.common.leader;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.integration.leader.AbstractCandidate;
import org.springframework.integration.leader.Context;

/**
 * The election candidate: on election takes the next epoch, then publishes {@link LeaderGrantedEvent}; on loss
 * publishes {@link LeaderRevokedEvent} once. Called on the election thread of Spring Integration's {@code
 * LockRegistryLeaderInitiator}; an exception in {@link #onGranted} makes it release the lock and call {@link
 * #onRevoked}.
 */
class EpochCandidate extends AbstractCandidate {

    private static final Logger log = LoggerFactory.getLogger(EpochCandidate.class);

    private final LeaderState state;
    private final LeaderEpochRepository epochs;
    private final ApplicationEventPublisher publisher;
    private final LeaderIdentity identity;

    EpochCandidate(
            LeaderIdentity identity,
            LeaderState state,
            LeaderEpochRepository epochs,
            ApplicationEventPublisher publisher) {
        super(identity.clientId(), state.role());
        this.identity = identity;
        this.state = state;
        this.epochs = epochs;
        this.publisher = publisher;
    }

    @Override
    public void onGranted(Context context) {
        long epoch = epochs.next(getRole(), identity.description());
        state.grant(epoch);
        log.info("Became leader for {} with epoch {} ({})", getRole(), epoch, identity.description());
        publisher.publishEvent(new LeaderGrantedEvent(getRole(), epoch));
    }

    @Override
    public void onRevoked(Context context) {
        revoke();
    }

    /** Ends the current term, if any, and tells the listeners; safe to call more than once. */
    void revoke() {
        state.revoke().ifPresent(epoch -> {
            log.info("No longer leader for {} (epoch {})", getRole(), epoch);
            publisher.publishEvent(new LeaderRevokedEvent(getRole(), epoch));
        });
    }
}
