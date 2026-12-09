package com.cryptotrading.account.service.impl;

import com.cryptotrading.account.client.LedgerClient;
import com.cryptotrading.account.mapper.UserProfileMapper;
import com.cryptotrading.account.model.enums.FundingStatus;
import com.cryptotrading.account.service.FundingService;
import com.cryptotrading.api.ledger.ProvisionResponse;
import com.cryptotrading.common.kafka.idempotency.ConsumedEvents;
import com.cryptotrading.common.mybatis.fill.ActorProvider;
import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.MeterRegistry;
import java.time.Clock;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * Account opening against ledger (P4-T05). The call to ledger is made outside any database transaction (the
 * profile exists already, committed); its outcome is stored with a conditional update. ledger allocates at most
 * once per user, so concurrent or repeated calls are safe.
 *
 * <p>Metric {@code account_provision_total{result}}: {@code funded} (ledger allocated on this call),
 * {@code insufficient_platform_funds} (stored for the first time; design.md 5.1.1 alerts on it), {@code error}
 * (ledger not reachable, tried again later).
 *
 * <p>A user left with INSUFFICIENT_PLATFORM_FUNDS is funded by an admin top-up in ledger; account learns of it from
 * the ALLOCATE event on ledger.events (P4-T06).
 */
@Service
public class FundingServiceImpl implements FundingService {

    private static final Logger log = LoggerFactory.getLogger(FundingServiceImpl.class);

    static final String METRIC = "account.provision";
    static final String CONSUMER = "account-funding";

    private final LedgerClient ledger;
    private final UserProfileMapper profiles;
    private final FundingRecords records;
    private final ConsumedEvents consumedEvents;
    private final ActorProvider actor;
    private final Clock clock;
    private final Counter funded;
    private final Counter insufficient;
    private final Counter errors;

    public FundingServiceImpl(
            LedgerClient ledger,
            UserProfileMapper profiles,
            FundingRecords records,
            ConsumedEvents consumedEvents,
            ActorProvider actor,
            ObjectProvider<Clock> clock,
            MeterRegistry meters) {
        this.ledger = ledger;
        this.profiles = profiles;
        this.records = records;
        this.consumedEvents = consumedEvents;
        this.actor = actor;
        this.clock = clock.getIfAvailable(Clock::systemUTC);
        this.funded = counter(meters, "funded");
        this.insufficient = counter(meters, "insufficient_platform_funds");
        this.errors = counter(meters, "error");
    }

    private static Counter counter(MeterRegistry meters, String result) {
        return Counter.builder(METRIC)
                .description("Account openings by outcome (ledger allocated, PLATFORM short of USD, ledger failed)")
                .tag("result", result)
                .register(meters);
    }

    /** Audited as ACCOUNT_PROVISION by {@link FundingRecords} (also when ledger fails). */
    @Override
    public FundingStatus provision(String userId) {
        ProvisionResponse response;
        try {
            response = ledger.provision(userId);
        } catch (RuntimeException e) {
            errors.increment();
            records.ledgerFailed(userId);
            log.warn("Opening the account of user {} failed, trying again on the next visit: {}", userId, e.toString());
            return FundingStatus.PENDING;
        }
        FundingStatus status = switch (response.fundingStatus()) {
            case FUNDED -> FundingStatus.FUNDED;
            case INSUFFICIENT_PLATFORM_FUNDS -> FundingStatus.INSUFFICIENT_PLATFORM_FUNDS;
        };
        boolean stored = records.settle(userId, status);
        if (response.newlyFunded()) {
            funded.increment();
            log.info("Opened the account of user {}", userId);
        } else if (status == FundingStatus.INSUFFICIENT_PLATFORM_FUNDS && stored) {
            insufficient.increment();
            log.warn("PLATFORM is short of USD: user {} was not funded", userId);
        }
        return status;
    }

    @Override
    @Transactional
    public boolean onUsdAllocated(UUID eventId, String userId) {
        if (!consumedEvents.markConsumed(CONSUMER, eventId)) {
            return false;
        }
        boolean funded = profiles.markFunded(userId, clock.instant(), actor.currentActor()) == 1;
        if (funded) {
            log.info("User {} got USD after PLATFORM was short: funded", userId);
        }
        return funded;
    }
}
