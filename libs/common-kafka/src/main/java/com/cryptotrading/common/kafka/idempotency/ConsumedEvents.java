package com.cryptotrading.common.kafka.idempotency;

import com.cryptotrading.common.mybatis.consumed.ConsumedEventStore;
import java.util.UUID;
import org.springframework.transaction.support.TransactionSynchronizationManager;

/**
 * Idempotent consumers (design.md 5.3.3): records in table {@code consumed_event} that a consumer has
 * handled an event, inside the business transaction. When the transaction rolls back, the mark is gone too,
 * so a redelivered event is handled again; when it commits, a redelivery is recognized and skipped.
 *
 * <pre>{@code
 * @Transactional
 * public void onOrderFilled(OrderFilled event) {
 *     if (!consumedEvents.markConsumed("ledger-fills", event.getEventId())) {
 *         return; // already handled
 *     }
 *     ... // business changes
 * }
 * }</pre>
 *
 * <p>Available when the service uses common-mybatis and creates the table (SQL in common-mybatis {@code
 * db/fragments/consumed_event.sql}).
 */
public class ConsumedEvents {

    private final ConsumedEventStore store;

    public ConsumedEvents(ConsumedEventStore store) {
        this.store = store;
    }

    /**
     * Marks the event as handled by {@code consumer}.
     *
     * @param consumer name of the consuming logic, stable across releases (e.g. {@code ledger-fills})
     * @return {@code true} the first time, {@code false} when the event was already handled (skip it)
     * @throws IllegalStateException when called outside a transaction: the mark would be committed even if
     *     the business change fails, and the event would be lost
     */
    public boolean markConsumed(String consumer, UUID eventId) {
        if (!TransactionSynchronizationManager.isActualTransactionActive()) {
            throw new IllegalStateException(
                    "markConsumed must run inside the business transaction (@Transactional in service.impl)");
        }
        return store.insertIfAbsent(consumer, eventId);
    }
}
