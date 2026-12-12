package com.cryptotrading.common.leader;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.BDDMockito.given;
import static org.mockito.Mockito.mock;

import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.springframework.integration.leader.Context;

class EpochCandidateTest {

    final LeaderEpochRepository epochs = mock(LeaderEpochRepository.class);
    final LeaderState state = new LeaderState("market-data");
    final List<Object> events = new ArrayList<>();
    final LeaderIdentity identity = new LeaderIdentity("0b1c2d3e-4f50-4617-8293-a4b5c6d7e8f9", "host:1/0b1c");
    final EpochCandidate candidate =
            new EpochCandidate(identity, new LeaderTerms(identity, state, epochs, events::add));
    final Context context = mock(Context.class);

    @Test
    void grantTakesTheNextEpochThenPublishes() {
        given(epochs.next("market-data", "host:1/0b1c")).willReturn(7L);

        candidate.onGranted(context);

        assertThat(state.isLeader()).isTrue();
        assertThat(state.epoch()).hasValue(7);
        assertThat(events).containsExactly(new LeaderGrantedEvent("market-data", 7));
        assertThat(candidate.getRole()).isEqualTo("market-data");
        assertThat(candidate.getId()).isEqualTo(identity.clientId());
    }

    @Test
    void revokePublishesOnceWithTheEndedEpoch() {
        given(epochs.next("market-data", "host:1/0b1c")).willReturn(3L);
        candidate.onGranted(context);

        candidate.revoke();
        candidate.onRevoked(context);

        assertThat(state.isLeader()).isFalse();
        assertThat(state.epoch()).isEmpty();
        assertThat(events)
                .containsExactly(new LeaderGrantedEvent("market-data", 3), new LeaderRevokedEvent("market-data", 3));
    }

    @Test
    void failedEpochMeansNoLeadership() {
        given(epochs.next("market-data", "host:1/0b1c")).willThrow(new IllegalStateException("database down"));

        assertThatThrownBy(() -> candidate.onGranted(context)).hasMessage("database down");
        candidate.onRevoked(context);

        assertThat(state.isLeader()).isFalse();
        assertThat(events).isEmpty();
    }
}
