package com.cryptotrading.ledger.projection.listener;

import com.cryptotrading.events.Topics;
import com.cryptotrading.events.ledger.BalanceChanged;
import com.cryptotrading.ledger.projection.model.ProjectionEvent;
import com.cryptotrading.ledger.projection.service.PortfolioProjectionService;
import org.springframework.kafka.annotation.KafkaListener;
import org.springframework.stereotype.Component;

/**
 * ledger.events → portfolio read model (design.md 5.4.7, 6.2). Own consumer group {@value #GROUP}, separate from
 * the write model; events are keyed by user, so one user's changes arrive in order on one partition. Idempotent by
 * balance version. Failures are retried and then go to the DLT (common-kafka).
 */
@Component
public class LedgerEventsProjectionListener {

    public static final String GROUP = "ledger-portfolio";

    private final PortfolioProjectionService projection;

    public LedgerEventsProjectionListener(PortfolioProjectionService projection) {
        this.projection = projection;
    }

    @KafkaListener(id = GROUP, groupId = GROUP, topics = Topics.LEDGER_EVENTS)
    public void onBalanceChanged(BalanceChanged event) {
        projection.apply(toProjection(event));
    }

    static ProjectionEvent toProjection(BalanceChanged event) {
        return new ProjectionEvent(
                event.getUserId(),
                event.getAsset(),
                event.getAvailableDelta().add(event.getFrozenDelta()),
                event.getAvailable().add(event.getFrozen()),
                event.getBalanceVersion(),
                event.getTxId(),
                event.getEntryType(),
                event.getRefType(),
                event.getRefId(),
                event.getOccurredAt());
    }
}
