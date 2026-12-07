package com.cryptotrading.account.listener;

import com.cryptotrading.account.service.FundingService;
import com.cryptotrading.common.core.money.Decimals;
import com.cryptotrading.events.Topics;
import com.cryptotrading.events.ledger.BalanceChanged;
import java.math.BigDecimal;
import org.springframework.kafka.annotation.KafkaListener;
import org.springframework.stereotype.Component;

/**
 * ledger.events for the funding status (P4-T06): an ALLOCATE that adds USD to a user's available balance (an admin
 * top-up) tells account the user is funded. Every other change is ignored before touching the database. Consumer
 * group {@code account} (common-kafka default); failures are retried and then go to the DLT.
 */
@Component
public class LedgerEventsListener {

    static final String ALLOCATE = "ALLOCATE";
    static final String USD = "USD";
    static final String PLATFORM_USER_ID = "0";

    private final FundingService fundingService;

    public LedgerEventsListener(FundingService fundingService) {
        this.fundingService = fundingService;
    }

    @KafkaListener(topics = Topics.LEDGER_EVENTS)
    public void onBalanceChanged(BalanceChanged event) {
        if (ALLOCATE.equals(event.getEntryType())
                && USD.equals(event.getAsset())
                && !PLATFORM_USER_ID.equals(event.getUserId())
                && Decimals.gt(event.getAvailableDelta(), BigDecimal.ZERO)) {
            fundingService.onUsdAllocated(event.getEventId(), event.getUserId());
        }
    }
}
