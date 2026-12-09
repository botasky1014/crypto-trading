package com.cryptotrading.ledger.projection.model;

import com.cryptotrading.common.core.money.Decimals;
import java.math.BigDecimal;

/**
 * How each kind of balance change moves a user's quantity, cost and realized profit (design.md 5.4.7, P7-T01). USD is
 * the unit of cost: its holding always costs its quantity, and only fees paid or refunded in USD realize profit on it.
 *
 * <ul>
 *   <li>TRADE: the two legs of a fill (same txId) are applied together. The asset leg and the USD leg give the price: a
 *       buy adds the asset at the USD paid, a sell realizes the USD received minus the average cost of what was sold.
 *       Two non-USD legs (no such pair today) move the cost of what was given to what was received.
 *   <li>FEE / FEE_ADJUST: a fee in the asset raises its average cost (same cost, less quantity), a refund lowers it; a
 *       fee in USD is a realized loss, a refund a realized gain.
 *   <li>DUST (account reset): the asset leaves without proceeds, its cost is a realized loss (user decision
 *       2026-12-09).
 *   <li>FREEZE / UNFREEZE: no change of the holding.
 *   <li>Anything else (ALLOCATE, RECLAIM, BALANCE_INIT, RECONCILE): funds coming in or going out, no profit. An asset
 *       coming in has no cost; an asset going out leaves at its average cost.
 * </ul>
 */
public final class CostRules {

    private CostRules() {}

    /** The two changes of a TRADE posting, in the order of the legs given. */
    public record TradeChanges(Holding.Change first, Holding.Change second) {

        public BigDecimal realized() {
            return first.realized().add(second.realized());
        }
    }

    /** Applies an event that is not a TRADE leg. */
    public static Holding.Change single(Holding holding, ProjectionEvent event) {
        BigDecimal delta = event.qtyDelta();
        if (event.isUsd()) {
            Holding usd = usd(event.qtyAfter());
            boolean fee = ProjectionEvent.FEE.equals(event.entryType())
                    || ProjectionEvent.FEE_ADJUST.equals(event.entryType());
            return new Holding.Change(usd, fee ? delta : BigDecimal.ZERO);
        }
        if (delta.signum() == 0) {
            return new Holding.Change(holding, BigDecimal.ZERO);
        }
        return switch (event.entryType()) {
            case ProjectionEvent.FEE, ProjectionEvent.FEE_ADJUST ->
                delta.signum() < 0 ? holding.payFee(delta.negate()) : holding.refundFee(delta);
            case ProjectionEvent.DUST -> holding.dispose(delta.negate(), BigDecimal.ZERO);
            default -> delta.signum() > 0 ? holding.acquire(delta, BigDecimal.ZERO) : atCost(holding, delta.negate());
        };
    }

    /** Applies both legs of a TRADE posting of one user. */
    public static TradeChanges trade(
            Holding first, ProjectionEvent firstLeg, Holding second, ProjectionEvent secondLeg) {
        if (firstLeg.isUsd() == secondLeg.isUsd()) {
            if (firstLeg.isUsd()) {
                // Two USD legs cannot happen (one balance per asset); keep the balances.
                return new TradeChanges(single(first, firstLeg), single(second, secondLeg));
            }
            return crossTrade(first, firstLeg, second, secondLeg);
        }
        if (firstLeg.isUsd()) {
            TradeChanges swapped = assetForUsd(second, secondLeg, firstLeg);
            return new TradeChanges(/* first= */ swapped.second(), /* second= */ swapped.first());
        }
        return assetForUsd(first, firstLeg, secondLeg);
    }

    /** First change: the asset; second: USD. */
    private static TradeChanges assetForUsd(Holding asset, ProjectionEvent assetLeg, ProjectionEvent usdLeg) {
        BigDecimal qty = assetLeg.qtyDelta();
        BigDecimal usd = usdLeg.qtyDelta();
        Holding.Change usdChange = new Holding.Change(usd(usdLeg.qtyAfter()), BigDecimal.ZERO);
        if (qty.signum() > 0) {
            return new TradeChanges(asset.acquire(qty, usd.negate().max(BigDecimal.ZERO)), usdChange);
        }
        if (qty.signum() < 0) {
            return new TradeChanges(asset.dispose(qty.negate(), usd.max(BigDecimal.ZERO)), usdChange);
        }
        return new TradeChanges(new Holding.Change(asset, BigDecimal.ZERO), usdChange);
    }

    /** Asset for asset: the cost of what was given becomes the cost of what was received; nothing realized. */
    private static TradeChanges crossTrade(
            Holding first, ProjectionEvent firstLeg, Holding second, ProjectionEvent secondLeg) {
        boolean firstGiven = firstLeg.qtyDelta().signum() < 0;
        if (firstGiven == secondLeg.qtyDelta().signum() < 0) {
            return new TradeChanges(single(first, firstLeg), single(second, secondLeg));
        }
        Holding given = firstGiven ? first : second;
        ProjectionEvent givenLeg = firstGiven ? firstLeg : secondLeg;
        Holding received = firstGiven ? second : first;
        ProjectionEvent receivedLeg = firstGiven ? secondLeg : firstLeg;
        BigDecimal cost = given.costOf(givenLeg.qtyDelta().negate());
        Holding.Change out = atCost(given, givenLeg.qtyDelta().negate());
        Holding.Change in = received.acquire(receivedLeg.qtyDelta(), cost);
        return firstGiven ? new TradeChanges(out, in) : new TradeChanges(in, out);
    }

    /** Removes {@code amount} at its average cost: nothing realized. */
    private static Holding.Change atCost(Holding holding, BigDecimal amount) {
        Holding.Change change = holding.dispose(amount, holding.costOf(amount));
        return new Holding.Change(change.holding(), BigDecimal.ZERO);
    }

    /**
     * The user's initial funds after a USD event (risk R06, P7-T02; user decision 2026-12-09): USD allocated since the
     * last reset. ALLOCATE adds; RECLAIM (the reset taking every USD back) starts again at 0; anything else keeps them.
     */
    public static BigDecimal initialFunds(BigDecimal current, ProjectionEvent event) {
        if (!event.isUsd()) {
            return current;
        }
        return switch (event.entryType()) {
            case ProjectionEvent.ALLOCATE -> current.add(event.qtyDelta());
            case ProjectionEvent.RECLAIM -> BigDecimal.ZERO;
            default -> current;
        };
    }

    /** A USD balance: costs what it holds. */
    public static Holding usd(BigDecimal qty) {
        return new Holding(qty, qty);
    }

    /**
     * The holding after an event, with the quantity of the event: the projection may have missed changes (started
     * after the events of a balance expired), so the event's balance wins; the cost is kept.
     */
    public static Holding align(Holding holding, BigDecimal qtyAfter, boolean isUsd) {
        if (isUsd) {
            return usd(qtyAfter);
        }
        if (Decimals.eq(holding.qty(), qtyAfter)) {
            return holding;
        }
        return new Holding(qtyAfter, holding.cost());
    }
}
