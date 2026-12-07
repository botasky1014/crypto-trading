package com.cryptotrading.common.mybatis.outbox;

import org.springframework.transaction.support.TransactionSynchronizationManager;

/**
 * Writes a message to table {@code outbox} in the current business transaction (design.md 5.4.4, P4-T01): the
 * message exists exactly when the business change is committed, and common-kafka's dispatcher delivers it
 * afterwards. Services that publish Avro events use common-kafka's {@code EventOutbox}, which encodes the event
 * and calls this.
 *
 * <p>Write the message after the business update it belongs to: a concurrent transaction on the same rows then
 * waits for the row lock and its message gets a higher id, so messages of one key keep the commit order.
 */
public class OutboxWriter {

    private final OutboxStore store;

    public OutboxWriter(OutboxStore store) {
        this.store = store;
    }

    /**
     * Inserts the message as pending.
     *
     * @throws IllegalStateException when called outside a transaction: the message would be committed even if
     *     the business change fails
     */
    public void write(OutboxMessage message) {
        if (!TransactionSynchronizationManager.isActualTransactionActive()) {
            throw new IllegalStateException(
                    "Outbox messages must be written inside the business transaction (@Transactional in service.impl)");
        }
        store.insert(message);
    }
}
