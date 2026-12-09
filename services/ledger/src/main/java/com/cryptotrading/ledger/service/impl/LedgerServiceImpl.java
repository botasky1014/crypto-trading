package com.cryptotrading.ledger.service.impl;

import com.cryptotrading.common.audit.Audited;
import com.cryptotrading.common.core.error.BusinessException;
import com.cryptotrading.common.core.money.Decimals;
import com.cryptotrading.ledger.exception.LedgerErrorCode;
import com.cryptotrading.ledger.mapper.AccountBalanceMapper;
import com.cryptotrading.ledger.mapper.BalanceFreezeMapper;
import com.cryptotrading.ledger.model.Accounts;
import com.cryptotrading.ledger.model.dto.FreezeResult;
import com.cryptotrading.ledger.model.dto.Posting;
import com.cryptotrading.ledger.model.dto.PostingLeg;
import com.cryptotrading.ledger.model.dto.PostingResult;
import com.cryptotrading.ledger.model.dto.TradeSettlement;
import com.cryptotrading.ledger.model.entity.AccountBalance;
import com.cryptotrading.ledger.model.entity.BalanceFreeze;
import com.cryptotrading.ledger.model.enums.AccountType;
import com.cryptotrading.ledger.model.enums.EntryType;
import com.cryptotrading.ledger.model.enums.FreezeStatus;
import com.cryptotrading.ledger.model.enums.TradeSide;
import com.cryptotrading.ledger.service.LedgerService;
import com.cryptotrading.ledger.service.PostingService;
import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import org.jspecify.annotations.Nullable;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/** The ledger operations (P4-T03), each a posting through {@link PostingService}. */
@Service
public class LedgerServiceImpl implements LedgerService {

    static final String REF_ORDER = "ORDER";
    static final String REF_RECONCILE_DIFF = "RECONCILE_DIFF";

    private static final String PLATFORM = Accounts.PLATFORM_USER_ID;

    private final PostingService postings;
    private final AccountBalanceMapper balances;
    private final BalanceFreezeMapper freezes;

    public LedgerServiceImpl(PostingService postings, AccountBalanceMapper balances, BalanceFreezeMapper freezes) {
        this.postings = postings;
        this.balances = balances;
        this.freezes = freezes;
    }

    // Audited where the allocation is decided: account opening (OpeningAllocation), admin top-up (AdminFunds).
    @Override
    @Transactional
    public PostingResult allocate(String userId, BigDecimal amount, String refType, String refId) {
        positive(amount, "amount");
        return postings.post(
                new Posting(EntryType.ALLOCATE, refType, refId, transfer(PLATFORM, userId, Accounts.USD, amount)));
    }

    @Override
    @Transactional
    @Audited(
            action = "FUNDS_RECLAIM",
            resourceType = LedgerSnapshots.BALANCE,
            resourceId = "#userId",
            reason = "#refType + ':' + #refId")
    public Optional<PostingResult> reclaim(String userId, String refType, String refId) {
        List<PostingLeg> legs = new ArrayList<>();
        // PLATFORM's rows are locked too, before the user's (the posting's lock order): locking only the user's
        // rows first would deadlock with a concurrent allocation, which locks PLATFORM first.
        for (AccountBalance balance : balances.selectForUpdate(List.of(PLATFORM, userId))) {
            BigDecimal available = Objects.requireNonNull(balance.getAvailable());
            if (userId.equals(balance.getUserId()) && available.signum() > 0) {
                legs.addAll(transfer(userId, PLATFORM, Objects.requireNonNull(balance.getAsset()), available));
            }
        }
        if (legs.isEmpty()) {
            return Optional.empty();
        }
        return Optional.of(postings.post(new Posting(EntryType.RECLAIM, refType, refId, legs)));
    }

    @Override
    @Transactional
    @Audited(
            action = "FUNDS_DUST",
            resourceType = LedgerSnapshots.BALANCE,
            resourceId = "#userId",
            reason = "#refType + ':' + #refId")
    public PostingResult dust(String userId, String asset, BigDecimal amount, String refType, String refId) {
        positive(amount, "amount");
        return postings.post(new Posting(EntryType.DUST, refType, refId, transfer(userId, PLATFORM, asset, amount)));
    }

    @Override
    @Transactional
    @Audited(
            action = "FUNDS_FREEZE",
            resourceType = LedgerSnapshots.FREEZE,
            resourceId = "#orderId",
            onBehalfOf = "#userId")
    public FreezeResult freeze(long orderId, String userId, String asset, BigDecimal amount) {
        positive(amount, "amount");
        BalanceFreeze freeze = new BalanceFreeze();
        freeze.setUserId(userId);
        freeze.setOrderId(orderId);
        freeze.setAsset(asset);
        freeze.setAmount(amount);
        if (freezes.insertIfAbsent(freeze) == 0) {
            BalanceFreeze existing = Objects.requireNonNull(freezes.selectByOrderIdForUpdate(orderId));
            if (userId.equals(existing.getUserId())
                    && asset.equals(existing.getAsset())
                    && Decimals.eq(amount, Objects.requireNonNull(existing.getAmount()))) {
                return new FreezeResult(orderId, asset, amount, false, null);
            }
            throw new BusinessException(
                            LedgerErrorCode.FREEZE_CONFLICT, "Order " + orderId + " already has another freeze")
                    .withProperty("orderId", orderId);
        }
        PostingResult posting = postings.post(new Posting(
                EntryType.FREEZE,
                REF_ORDER,
                Long.toString(orderId),
                List.of(
                        new PostingLeg(userId, asset, AccountType.AVAILABLE, amount.negate()),
                        new PostingLeg(userId, asset, AccountType.FROZEN, amount))));
        return new FreezeResult(orderId, asset, amount, true, posting);
    }

    @Override
    @Transactional
    @Audited(action = "FUNDS_RELEASE", resourceType = LedgerSnapshots.FREEZE, resourceId = "#orderId")
    public Optional<PostingResult> unfreeze(long orderId) {
        BalanceFreeze freeze = lockFreeze(orderId);
        if (freeze.getStatus() == FreezeStatus.CLOSED) {
            return Optional.empty();
        }
        BigDecimal remaining = freeze.remaining();
        freeze.setReleased(Objects.requireNonNull(freeze.getReleased()).add(remaining));
        freeze.setStatus(FreezeStatus.CLOSED);
        freezes.updateById(freeze);
        if (remaining.signum() == 0) {
            return Optional.empty();
        }
        String userId = Objects.requireNonNull(freeze.getUserId());
        String asset = Objects.requireNonNull(freeze.getAsset());
        return Optional.of(postings.post(new Posting(
                EntryType.UNFREEZE,
                REF_ORDER,
                Long.toString(orderId),
                List.of(
                        new PostingLeg(userId, asset, AccountType.FROZEN, remaining.negate()),
                        new PostingLeg(userId, asset, AccountType.AVAILABLE, remaining)))));
    }

    @Override
    @Transactional
    public PostingResult settleTrade(TradeSettlement trade) {
        positive(trade.qty(), "qty");
        positive(trade.price(), "price");
        BalanceFreeze freeze = lockFreeze(trade.orderId());
        boolean buy = trade.side() == TradeSide.BUY;
        String spentAsset = buy ? trade.quoteAsset() : trade.baseAsset();
        String receivedAsset = buy ? trade.baseAsset() : trade.quoteAsset();
        if (freeze.getStatus() != FreezeStatus.ACTIVE
                || !spentAsset.equals(freeze.getAsset())
                || !trade.userId().equals(freeze.getUserId())) {
            throw new BusinessException(
                    LedgerErrorCode.FREEZE_NOT_USABLE,
                    "Freeze of order " + trade.orderId() + " cannot settle a " + trade.side() + " fill of "
                            + spentAsset);
        }
        BigDecimal value = Decimals.roundDown(trade.qty().multiply(trade.price()), Decimals.STORAGE_SCALE);
        BigDecimal spent = buy ? value : trade.qty();
        BigDecimal received = buy ? trade.qty() : value;
        BigDecimal fromFrozen = spent.min(freeze.remaining());
        BigDecimal fromAvailable = spent.subtract(fromFrozen);

        String userId = trade.userId();
        List<PostingLeg> legs = new ArrayList<>();
        if (fromFrozen.signum() > 0) {
            legs.add(new PostingLeg(userId, spentAsset, AccountType.FROZEN, fromFrozen.negate()));
        }
        if (fromAvailable.signum() > 0) {
            legs.add(new PostingLeg(userId, spentAsset, AccountType.AVAILABLE, fromAvailable.negate()));
        }
        legs.add(new PostingLeg(userId, spentAsset, AccountType.EXTERNAL, spent));
        if (received.signum() > 0) {
            legs.add(new PostingLeg(userId, receivedAsset, AccountType.AVAILABLE, received));
            legs.add(new PostingLeg(userId, receivedAsset, AccountType.EXTERNAL, received.negate()));
        }

        freeze.setConsumed(Objects.requireNonNull(freeze.getConsumed()).add(fromFrozen));
        if (freeze.remaining().signum() == 0) {
            freeze.setStatus(FreezeStatus.CLOSED);
        }
        freezes.updateById(freeze);
        return postings.post(new Posting(EntryType.TRADE, REF_ORDER, Long.toString(trade.orderId()), legs));
    }

    @Override
    @Transactional
    public PostingResult chargeFee(long orderId, String userId, String asset, BigDecimal fee) {
        positive(fee, "fee");
        return postings.post(new Posting(
                EntryType.FEE,
                REF_ORDER,
                Long.toString(orderId),
                List.of(
                        new PostingLeg(userId, asset, AccountType.AVAILABLE, fee.negate()),
                        new PostingLeg(PLATFORM, asset, AccountType.FEE, fee))));
    }

    @Override
    @Transactional
    @Audited(
            action = "FEE_ADJUST",
            resourceType = LedgerSnapshots.BALANCE,
            resourceId = "#userId ?: '0'",
            reason = "#refType + ':' + #refId")
    public PostingResult adjustFee(
            @Nullable String userId, String asset, BigDecimal refund, String refType, String refId) {
        nonZero(refund, "refund");
        String account = userId == null ? PLATFORM : userId;
        return postings.post(new Posting(
                EntryType.FEE_ADJUST,
                refType,
                refId,
                List.of(
                        new PostingLeg(account, asset, AccountType.AVAILABLE, refund),
                        new PostingLeg(PLATFORM, asset, AccountType.FEE, refund.negate()))));
    }

    // Audited where the difference is confirmed (ReconcileServiceImpl.confirm, BALANCE_ADJUST).
    @Override
    @Transactional
    public PostingResult reconcileAdjust(String asset, BigDecimal diff, long reconcileDiffId) {
        nonZero(diff, "diff");
        return postings.post(new Posting(
                EntryType.RECONCILE,
                REF_RECONCILE_DIFF,
                Long.toString(reconcileDiffId),
                List.of(
                        new PostingLeg(PLATFORM, asset, AccountType.AVAILABLE, diff),
                        new PostingLeg(PLATFORM, asset, AccountType.EXTERNAL, diff.negate()))));
    }

    private BalanceFreeze lockFreeze(long orderId) {
        BalanceFreeze freeze = freezes.selectByOrderIdForUpdate(orderId);
        if (freeze == null) {
            throw new BusinessException(LedgerErrorCode.FREEZE_NOT_FOUND, "No freeze for order " + orderId)
                    .withProperty("orderId", orderId);
        }
        return freeze;
    }

    /** Available balance from one account to another. */
    private static List<PostingLeg> transfer(String from, String to, String asset, BigDecimal amount) {
        return List.of(
                new PostingLeg(from, asset, AccountType.AVAILABLE, amount.negate()),
                new PostingLeg(to, asset, AccountType.AVAILABLE, amount));
    }

    private static void positive(BigDecimal value, String name) {
        if (value.signum() <= 0) {
            throw new BusinessException(LedgerErrorCode.INVALID_AMOUNT, name + " must be positive: " + value);
        }
    }

    private static void nonZero(BigDecimal value, String name) {
        if (value.signum() == 0) {
            throw new BusinessException(LedgerErrorCode.INVALID_AMOUNT, name + " must not be zero");
        }
    }
}
