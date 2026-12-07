package com.cryptotrading.ledger.service;

import com.cryptotrading.ledger.model.dto.FreezeResult;
import com.cryptotrading.ledger.model.dto.PostingResult;
import com.cryptotrading.ledger.model.dto.TradeSettlement;
import java.math.BigDecimal;
import java.util.Optional;
import org.jspecify.annotations.Nullable;

/**
 * Every ledger operation (design.md 5.4.2–5.4.6), each one posting in one transaction. P4 uses allocate, freeze and
 * unfreeze; the others are wired in P5 (trades, fees) and P6 (reset, dust), P4-T08 (reconcile).
 */
public interface LedgerService {

    /** ALLOCATE: PLATFORM USD available −amount, user USD available +amount (account opening, admin top-up). */
    PostingResult allocate(String userId, BigDecimal amount, String refType, String refId);

    /**
     * RECLAIM: every positive available balance of the user back to PLATFORM (account reset). Frozen balances stay.
     *
     * @return empty when the user had nothing available
     */
    Optional<PostingResult> reclaim(String userId, String refType, String refId);

    /** DUST: a remainder of an asset too small to sell, from the user to PLATFORM. */
    PostingResult dust(String userId, String asset, BigDecimal amount, String refType, String refId);

    /**
     * FREEZE: user available −amount, frozen +amount, and the order's freeze. Idempotent per order: the same request
     * again returns the existing freeze unchanged; a different one fails with FREEZE_CONFLICT.
     */
    FreezeResult freeze(long orderId, String userId, String asset, BigDecimal amount);

    /**
     * UNFREEZE: releases what is still frozen for the order (final order state) and closes the freeze.
     *
     * @return empty when nothing was left (already closed or fully consumed)
     */
    Optional<PostingResult> unfreeze(long orderId);

    /**
     * TRADE: books one fill against the order's freeze. Buy: quote frozen −cost (excess over the remaining freeze
     * from available), base available +qty; sell: base frozen −qty (excess from available), quote available
     * +proceeds. Each asset is balanced by an EXTERNAL leg of the same user (decided 2026-12-07).
     */
    PostingResult settleTrade(TradeSettlement trade);

    /** FEE: the estimated fee from the user's available balance of the received asset into PLATFORM's FEE account. */
    PostingResult chargeFee(long orderId, String userId, String asset, BigDecimal fee);

    /**
     * FEE_ADJUST: corrects an estimated fee once Alpaca's real fee is known. {@code refund} > 0 gives money back,
     * < 0 charges more; the counterpart is PLATFORM's FEE account.
     *
     * @param userId the user of the matched order, {@code null} when the difference cannot be matched (PLATFORM)
     */
    PostingResult adjustFee(@Nullable String userId, String asset, BigDecimal refund, String refType, String refId);

    /** RECONCILE: PLATFORM available +diff (may be negative) against EXTERNAL, after an admin confirmed a diff. */
    PostingResult reconcileAdjust(String asset, BigDecimal diff, long reconcileDiffId);
}
