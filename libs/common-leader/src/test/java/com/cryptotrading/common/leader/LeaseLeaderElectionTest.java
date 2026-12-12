package com.cryptotrading.common.leader;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.BDDMockito.given;
import static org.mockito.Mockito.mock;

import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.springframework.boot.availability.AvailabilityChangeEvent;
import org.springframework.boot.availability.LivenessState;
import org.springframework.cloud.kubernetes.commons.leader.election.events.StartLeadingEvent;
import org.springframework.cloud.kubernetes.commons.leader.election.events.StopLeadingEvent;
import org.springframework.context.ApplicationEventPublisher;

class LeaseLeaderElectionTest {

    final LeaderEpochRepository epochs = mock(LeaderEpochRepository.class);
    final LeaderState state = new LeaderState("market-data");
    final List<Object> events = new ArrayList<>();
    final ApplicationEventPublisher publisher = events::add;
    final LeaderIdentity identity = new LeaderIdentity("0b1c2d3e-4f50-4617-8293-a4b5c6d7e8f9", "pod-a:1/0b1c");
    final LeaseLeaderElection election =
            new LeaseLeaderElection(new LeaderTerms(identity, state, epochs, publisher), publisher);

    @Test
    void leaseStartsATermWithTheNextEpochAndItsLossEndsIt() {
        given(epochs.next("market-data", "pod-a:1/0b1c")).willReturn(5L);
        election.start();

        election.onStartLeading(new StartLeadingEvent("pod-a"));
        assertThat(state.epoch()).hasValue(5);

        election.onStopLeading(new StopLeadingEvent("pod-a"));
        election.onStopLeading(new StopLeadingEvent("pod-a"));
        assertThat(state.isLeader()).isFalse();
        assertThat(events)
                .containsExactly(new LeaderGrantedEvent("market-data", 5), new LeaderRevokedEvent("market-data", 5));
    }

    @Test
    void stopEndsTheTermBeforeTheLeaseIsReleased() {
        given(epochs.next("market-data", "pod-a:1/0b1c")).willReturn(2L);
        election.start();
        election.onStartLeading(new StartLeadingEvent("pod-a"));

        election.stop();

        assertThat(election.isRunning()).isFalse();
        assertThat(state.isLeader()).isFalse();
        assertThat(events).last().isEqualTo(new LeaderRevokedEvent("market-data", 2));
    }

    @Test
    void leaseAcquiredWhileStoppedStartsNoTerm() {
        election.onStartLeading(new StartLeadingEvent("pod-a"));

        assertThat(state.isLeader()).isFalse();
        assertThat(events).isEmpty();
    }

    @Test
    void failedStartEndsTheTermAndReportsBrokenLiveness() {
        given(epochs.next("market-data", "pod-a:1/0b1c")).willReturn(9L);
        List<Object> seen = new ArrayList<>();
        ApplicationEventPublisher failing = event -> {
            seen.add(event);
            if (event instanceof LeaderGrantedEvent) {
                throw new IllegalStateException("stream did not start");
            }
        };
        LeaseLeaderElection failingElection =
                new LeaseLeaderElection(new LeaderTerms(identity, state, epochs, failing), failing);
        failingElection.start();

        failingElection.onStartLeading(new StartLeadingEvent("pod-a"));

        assertThat(state.isLeader()).isFalse();
        assertThat(seen).hasSize(3);
        assertThat(seen.get(1)).isEqualTo(new LeaderRevokedEvent("market-data", 9));
        assertThat(seen.get(2))
                .isInstanceOfSatisfying(
                        AvailabilityChangeEvent.class,
                        e -> assertThat(e.getState()).isEqualTo(LivenessState.BROKEN));
    }
}
