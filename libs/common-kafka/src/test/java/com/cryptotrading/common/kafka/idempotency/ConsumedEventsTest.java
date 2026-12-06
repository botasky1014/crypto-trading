package com.cryptotrading.common.kafka.idempotency;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import com.cryptotrading.common.mybatis.consumed.ConsumedEventStore;
import java.util.UUID;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.transaction.support.TransactionSynchronizationManager;

class ConsumedEventsTest {

    final ConsumedEventStore store = mock(ConsumedEventStore.class);
    final ConsumedEvents consumedEvents = new ConsumedEvents(store);
    final UUID eventId = UUID.fromString("0c9e7a52-6d3b-4f1a-8e2c-5b4a3d2c1e0f");

    @AfterEach
    void endTransaction() {
        TransactionSynchronizationManager.setActualTransactionActive(false);
    }

    @Test
    void outsideATransactionIsRejected() {
        assertThatThrownBy(() -> consumedEvents.markConsumed("ledger-fills", eventId))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("business transaction");
        verifyNoInteractions(store);
    }

    @Test
    void insideATransactionReportsWhetherTheEventIsNew() {
        TransactionSynchronizationManager.setActualTransactionActive(true);
        when(store.insertIfAbsent("ledger-fills", eventId)).thenReturn(true, false);

        assertThat(consumedEvents.markConsumed("ledger-fills", eventId)).isTrue();
        assertThat(consumedEvents.markConsumed("ledger-fills", eventId)).isFalse();
    }
}
