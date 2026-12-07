package com.cryptotrading.account.listener;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;

import com.cryptotrading.account.service.FundingService;
import com.cryptotrading.events.ledger.BalanceChanged;
import java.math.BigDecimal;
import java.time.Instant;
import java.util.UUID;
import org.junit.jupiter.api.Test;

class LedgerEventsListenerTest {

    static final String USER = "3b4c5d6e-0000-4000-8000-000000000001";

    final FundingService funding = mock(FundingService.class);
    final LedgerEventsListener listener = new LedgerEventsListener(funding);

    static BalanceChanged event(UUID eventId, String userId, String entryType, String asset, String delta) {
        return BalanceChanged.newBuilder()
                .setEventId(eventId)
                .setOccurredAt(Instant.now())
                .setProducer("ledger")
                .setUserId(userId)
                .setAsset(asset)
                .setAvailable(BigDecimal.TEN)
                .setFrozen(BigDecimal.ZERO)
                .setAvailableDelta(new BigDecimal(delta))
                .setFrozenDelta(BigDecimal.ZERO)
                .setBalanceVersion(1)
                .setTxId(UUID.randomUUID())
                .setEntryType(entryType)
                .build();
    }

    @Test
    void usdAllocatedToAUserIsHandedOn() {
        UUID eventId = UUID.randomUUID();

        listener.onBalanceChanged(event(eventId, USER, "ALLOCATE", "USD", "1000"));

        verify(funding).onUsdAllocated(eventId, USER);
    }

    @Test
    void everythingElseIsIgnored() {
        listener.onBalanceChanged(event(UUID.randomUUID(), "0", "ALLOCATE", "USD", "-1000"));
        listener.onBalanceChanged(event(UUID.randomUUID(), USER, "ALLOCATE", "BTC", "1"));
        listener.onBalanceChanged(event(UUID.randomUUID(), USER, "UNFREEZE", "USD", "100"));
        listener.onBalanceChanged(event(UUID.randomUUID(), USER, "RECLAIM", "USD", "-1000"));
        listener.onBalanceChanged(event(UUID.randomUUID(), USER, "ALLOCATE", "USD", "0"));

        verify(funding, never()).onUsdAllocated(any(), anyString());
    }
}
