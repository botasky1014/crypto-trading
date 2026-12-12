package com.cryptotrading.common.leader;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.context.ApplicationEventPublisher;

/**
 * Beginning and end of a leader's term, whatever elected it (the JDBC lock or, in the {@code k8s-native} experiment,
 * a Kubernetes Lease): on election takes the next epoch, then publishes {@link LeaderGrantedEvent}; at the end
 * publishes {@link LeaderRevokedEvent} once.
 */
class LeaderTerms {

    private static final Logger log = LoggerFactory.getLogger(LeaderTerms.class);

    private final LeaderIdentity identity;
    private final LeaderState state;
    private final LeaderEpochRepository epochs;
    private final ApplicationEventPublisher publisher;

    LeaderTerms(
            LeaderIdentity identity,
            LeaderState state,
            LeaderEpochRepository epochs,
            ApplicationEventPublisher publisher) {
        this.identity = identity;
        this.state = state;
        this.epochs = epochs;
        this.publisher = publisher;
    }

    String role() {
        return state.role();
    }

    /**
     * Starts a term. Throws when the epoch cannot be taken (no leadership then) or when a listener of {@link
     * LeaderGrantedEvent} throws (the term has begun: the caller ends it with {@link #end()}).
     */
    void begin() {
        long epoch = epochs.next(state.role(), identity.description());
        state.grant(epoch);
        log.info("Became leader for {} with epoch {} ({})", state.role(), epoch, identity.description());
        publisher.publishEvent(new LeaderGrantedEvent(state.role(), epoch));
    }

    /** Ends the current term, if any, and tells the listeners; safe to call more than once. */
    void end() {
        state.revoke().ifPresent(epoch -> {
            log.info("No longer leader for {} (epoch {})", state.role(), epoch);
            publisher.publishEvent(new LeaderRevokedEvent(state.role(), epoch));
        });
    }
}
