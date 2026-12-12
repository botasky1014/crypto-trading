package com.cryptotrading.common.leader;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.availability.AvailabilityChangeEvent;
import org.springframework.boot.availability.LivenessState;
import org.springframework.cloud.kubernetes.commons.leader.election.events.StartLeadingEvent;
import org.springframework.cloud.kubernetes.commons.leader.election.events.StopLeadingEvent;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.context.SmartLifecycle;
import org.springframework.context.event.EventListener;

/**
 * The election of the {@code k8s-native} experiment (P9-T08, docs/experiments/k8s-native.md): Spring Cloud
 * Kubernetes elects the leader through a {@code coordination.k8s.io} Lease and publishes {@link StartLeadingEvent} /
 * {@link StopLeadingEvent}; this turns them into terms with a fencing epoch ({@link LeaderTerms}, table {@code
 * leader_epoch}, the same as the JDBC election), so the {@code x-leader-epoch} header and its consumers stay as they
 * are.
 *
 * <p>Differences to the JDBC election ({@link LeaderElection}):
 *
 * <ul>
 *   <li>Spring Cloud Kubernetes joins the election only once the Pod is ready, and holds the Lease on its own thread;
 *       there is no way to give it up and stay a candidate. So when the work of a new term cannot start (a listener
 *       of {@link LeaderGrantedEvent} throws, or the epoch cannot be taken) the term ends and the instance reports
 *       itself broken (liveness): Kubernetes restarts it, which releases the Lease, and another instance takes over.
 *   <li>Graceful handover: {@link #stop()} (phase {@link SmartLifecycle#DEFAULT_PHASE}, among the first lifecycle
 *       beans to stop) ends the term while the Lease is still held; Spring Cloud Kubernetes releases the Lease later,
 *       when its initiator bean is destroyed.
 * </ul>
 */
public class LeaseLeaderElection implements SmartLifecycle {

    private static final Logger log = LoggerFactory.getLogger(LeaseLeaderElection.class);

    private final LeaderTerms terms;
    private final ApplicationEventPublisher publisher;
    private volatile boolean running;

    LeaseLeaderElection(LeaderTerms terms, ApplicationEventPublisher publisher) {
        this.terms = terms;
        this.publisher = publisher;
    }

    /** On the thread of the Kubernetes leader elector, which holds the Lease for this instance now. */
    @EventListener
    public synchronized void onStartLeading(StartLeadingEvent event) {
        if (!running) {
            log.info("Lease for {} acquired while stopping; not starting a term", terms.role());
            return;
        }
        try {
            terms.begin();
        } catch (RuntimeException e) {
            log.error(
                    "Could not start the leader's work for {}; restarting the instance to release the Lease",
                    terms.role(),
                    e);
            terms.end();
            AvailabilityChangeEvent.publish(publisher, this, LivenessState.BROKEN);
        }
    }

    @EventListener
    public synchronized void onStopLeading(StopLeadingEvent event) {
        terms.end();
    }

    @Override
    public void start() {
        log.info("Taking part in the Kubernetes Lease election for {}", terms.role());
        running = true;
    }

    @Override
    public synchronized void stop() {
        running = false;
        terms.end();
    }

    @Override
    public boolean isRunning() {
        return running;
    }
}
