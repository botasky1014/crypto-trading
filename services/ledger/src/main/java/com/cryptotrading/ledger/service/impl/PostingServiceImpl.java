package com.cryptotrading.ledger.service.impl;

import com.cryptotrading.common.core.error.BusinessException;
import com.cryptotrading.common.core.money.Decimals;
import com.cryptotrading.common.kafka.outbox.EventOutbox;
import com.cryptotrading.common.mybatis.fill.ActorProvider;
import com.cryptotrading.events.Topics;
import com.cryptotrading.events.ledger.BalanceChanged;
import com.cryptotrading.ledger.exception.LedgerErrorCode;
import com.cryptotrading.ledger.mapper.AccountBalanceMapper;
import com.cryptotrading.ledger.mapper.LedgerEntryMapper;
import com.cryptotrading.ledger.model.Accounts;
import com.cryptotrading.ledger.model.dto.BalanceChange;
import com.cryptotrading.ledger.model.dto.Posting;
import com.cryptotrading.ledger.model.dto.PostingLeg;
import com.cryptotrading.ledger.model.dto.PostingResult;
import com.cryptotrading.ledger.model.entity.AccountBalance;
import com.cryptotrading.ledger.model.entity.LedgerEntry;
import com.cryptotrading.ledger.model.enums.AccountType;
import com.cryptotrading.ledger.service.PostingService;
import java.math.BigDecimal;
import java.time.Clock;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.TreeMap;
import java.util.UUID;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.core.env.Environment;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * Posting core (P4-T03). Balance rows are created on demand and changed in (userId, asset) order (Java string order,
 * which is PostgreSQL's {@code COLLATE "C"}), so concurrent postings over the same rows cannot deadlock; code that
 * locks balance rows itself must use the same order ({@code AccountBalanceMapper.selectForUpdate}). The update adds deltas under the row lock without comparing
 * versions (decided 2026-12-07): only a real shortage fails, concurrent writers are never lost. Events are written
 * after the updates, so the outbox keeps the commit order per user.
 */
@Service
public class PostingServiceImpl implements PostingService {

    /** Orders balance keys: user, then asset. */
    private record BalanceKey(String userId, String asset) implements Comparable<BalanceKey> {

        private static final Comparator<BalanceKey> ORDER =
                Comparator.comparing(BalanceKey::userId).thenComparing(BalanceKey::asset);

        @Override
        public int compareTo(BalanceKey other) {
            return ORDER.compare(this, other);
        }
    }

    private record Delta(BigDecimal available, BigDecimal frozen) {

        static final Delta ZERO = new Delta(BigDecimal.ZERO, BigDecimal.ZERO);

        Delta plus(AccountType type, BigDecimal amount) {
            return switch (type) {
                case AVAILABLE -> new Delta(available.add(amount), frozen);
                case FROZEN -> new Delta(available, frozen.add(amount));
                case EXTERNAL, FEE -> this;
            };
        }

        boolean isZero() {
            return available.signum() == 0 && frozen.signum() == 0;
        }
    }

    private final AccountBalanceMapper balances;
    private final LedgerEntryMapper entries;
    private final EventOutbox outbox;
    private final ActorProvider actor;
    private final Clock clock;
    private final String producer;

    public PostingServiceImpl(
            AccountBalanceMapper balances,
            LedgerEntryMapper entries,
            EventOutbox outbox,
            ActorProvider actor,
            ObjectProvider<Clock> clock,
            Environment environment) {
        this.balances = balances;
        this.entries = entries;
        this.outbox = outbox;
        this.actor = actor;
        this.clock = clock.getIfAvailable(Clock::systemUTC);
        this.producer = environment.getProperty("spring.application.name", "ledger");
    }

    @Override
    @Transactional
    public PostingResult post(Posting posting) {
        validate(posting);
        Map<BalanceKey, Delta> deltas = new TreeMap<>();
        for (PostingLeg leg : posting.legs()) {
            deltas.merge(
                    new BalanceKey(leg.userId(), leg.asset()),
                    Delta.ZERO.plus(leg.accountType(), leg.amount()),
                    (a, b) -> new Delta(
                            a.available().add(b.available()), a.frozen().add(b.frozen())));
        }
        deltas.values().removeIf(Delta::isZero);

        Instant now = clock.instant();
        String by = actor.currentActor();
        for (BalanceKey key : deltas.keySet()) {
            AccountBalance row = new AccountBalance();
            row.setUserId(key.userId());
            row.setAsset(key.asset());
            balances.insertIfAbsent(row);
        }
        List<BalanceChange> changes = new ArrayList<>();
        for (Map.Entry<BalanceKey, Delta> entry : deltas.entrySet()) {
            BalanceKey key = entry.getKey();
            Delta delta = entry.getValue();
            AccountBalance after =
                    balances.applyDelta(key.userId(), key.asset(), delta.available(), delta.frozen(), now, by);
            if (after == null) {
                throw insufficient(key, delta);
            }
            changes.add(new BalanceChange(
                    key.userId(),
                    key.asset(),
                    Objects.requireNonNull(after.getAvailable()),
                    Objects.requireNonNull(after.getFrozen()),
                    delta.available(),
                    delta.frozen(),
                    Objects.requireNonNull(after.getVersion())));
        }

        UUID txId = UUID.randomUUID();
        for (PostingLeg leg : posting.legs()) {
            LedgerEntry row = new LedgerEntry();
            row.setTxId(txId);
            row.setUserId(leg.userId());
            row.setAsset(leg.asset());
            row.setAccountType(leg.accountType());
            row.setAmount(leg.amount());
            row.setEntryType(posting.entryType());
            row.setRefType(posting.refType());
            row.setRefId(posting.refId());
            entries.insert(row);
        }

        Instant occurredAt = now.truncatedTo(ChronoUnit.MICROS);
        for (BalanceChange change : changes) {
            outbox.publish(Topics.LEDGER_EVENTS, change.userId(), event(posting, txId, change, occurredAt));
        }
        return new PostingResult(txId, changes);
    }

    private BalanceChanged event(Posting posting, UUID txId, BalanceChange change, Instant occurredAt) {
        return BalanceChanged.newBuilder()
                .setEventId(UUID.randomUUID())
                .setOccurredAt(occurredAt)
                .setProducer(producer)
                .setUserId(change.userId())
                .setAsset(change.asset())
                .setAvailable(storage(change.available()))
                .setFrozen(storage(change.frozen()))
                .setAvailableDelta(storage(change.availableDelta()))
                .setFrozenDelta(storage(change.frozenDelta()))
                .setBalanceVersion(change.version())
                .setTxId(txId)
                .setEntryType(posting.entryType().name())
                .setRefType(posting.refType())
                .setRefId(posting.refId())
                .build();
    }

    /** Avro decimal(38,18) needs exactly scale 18; amounts never have more decimals (validated). */
    private static BigDecimal storage(BigDecimal value) {
        return value.setScale(Decimals.STORAGE_SCALE);
    }

    private static void validate(Posting posting) {
        if (posting.legs().isEmpty()) {
            throw new BusinessException(LedgerErrorCode.UNBALANCED_POSTING, "A posting needs entries");
        }
        Map<String, BigDecimal> sums = new TreeMap<>();
        for (PostingLeg leg : posting.legs()) {
            BigDecimal amount = leg.amount();
            if (amount.signum() == 0 || amount.stripTrailingZeros().scale() > Decimals.STORAGE_SCALE) {
                throw new BusinessException(
                        LedgerErrorCode.INVALID_AMOUNT,
                        "Entry amounts must be non-zero with at most " + Decimals.STORAGE_SCALE + " decimal places: "
                                + amount.toPlainString());
            }
            sums.merge(leg.asset(), amount, BigDecimal::add);
        }
        sums.forEach((asset, sum) -> {
            if (sum.signum() != 0) {
                throw new BusinessException(
                        LedgerErrorCode.UNBALANCED_POSTING,
                        posting.entryType() + " entries of " + asset + " sum to " + sum.toPlainString() + ", not 0");
            }
        });
    }

    private static BusinessException insufficient(BalanceKey key, Delta delta) {
        boolean platform = Accounts.PLATFORM_USER_ID.equals(key.userId());
        BusinessException error = new BusinessException(
                platform ? LedgerErrorCode.INSUFFICIENT_PLATFORM_FUNDS : LedgerErrorCode.INSUFFICIENT_BALANCE,
                "Insufficient " + key.asset() + (platform ? " in PLATFORM" : " balance"));
        error.withProperty("asset", key.asset());
        if (delta.available().signum() < 0) {
            error.withProperty("required", delta.available().negate().toPlainString());
        }
        return error;
    }
}
