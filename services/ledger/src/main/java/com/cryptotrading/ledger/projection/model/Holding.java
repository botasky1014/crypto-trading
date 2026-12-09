package com.cryptotrading.ledger.projection.model;

import com.cryptotrading.common.core.money.Decimals;
import java.math.BigDecimal;
import java.math.MathContext;
import java.math.RoundingMode;

/**
 * Quantity and USD cost of one asset of a user (design.md 5.4.7, P7-T01): moving weighted average cost. Each change
 * returns the new holding and the profit it realized (negative: loss).
 *
 * <ul>
 *   <li>Buying adds quantity and the USD paid; the average is the total cost over the total quantity.
 *   <li>Selling removes the sold share of the cost at the average; the profit is the proceeds minus that cost.
 *   <li>A fee taken from the asset itself lowers the quantity but keeps the cost (the average rises): the fee is part
 *       of the cost. A refund of such a fee adds quantity at no cost.
 *   <li>Giving an asset away without proceeds (dust, reclaim) realizes its cost as a loss.
 * </ul>
 *
 * Costs are cut to 18 decimals ({@link Decimals#STORAGE_SCALE}); the last unit of a holding takes the whole remaining
 * cost, so nothing is left over.
 *
 * @param qty quantity held, never negative
 * @param cost USD paid for {@code qty}, never negative
 */
public record Holding(BigDecimal qty, BigDecimal cost) {

    public static final Holding EMPTY = new Holding(BigDecimal.ZERO, BigDecimal.ZERO);

    /** The new holding and the profit realized by the change. */
    public record Change(Holding holding, BigDecimal realized) {}

    /** Clamps to a valid holding: no negative quantity or cost, no cost without quantity; zero is always 0. */
    public Holding {
        qty = qty.signum() > 0 ? qty : BigDecimal.ZERO;
        cost = qty.signum() > 0 && cost.signum() > 0 ? cost : BigDecimal.ZERO;
    }

    /** USD per unit, 0 without a holding. */
    public BigDecimal avgCost() {
        if (qty.signum() == 0) {
            return BigDecimal.ZERO;
        }
        return cost.divide(qty, Decimals.STORAGE_SCALE, RoundingMode.DOWN);
    }

    /** Buys {@code amount} for {@code paid} USD (0 for an asset received for free). */
    public Change acquire(BigDecimal amount, BigDecimal paid) {
        return new Change(new Holding(qty.add(amount), cost.add(paid)), BigDecimal.ZERO);
    }

    /** Sells or gives away {@code amount} for {@code proceeds} USD; realizes proceeds minus its share of the cost. */
    public Change dispose(BigDecimal amount, BigDecimal proceeds) {
        BigDecimal removed = costOf(amount);
        return new Change(new Holding(qty.subtract(amount), cost.subtract(removed)), proceeds.subtract(removed));
    }

    /** A fee paid in this asset: less quantity, same cost; paying the last unit realizes the whole cost as a loss. */
    public Change payFee(BigDecimal amount) {
        BigDecimal left = qty.subtract(amount);
        if (left.signum() <= 0) {
            return new Change(EMPTY, cost.negate());
        }
        return new Change(new Holding(left, cost), BigDecimal.ZERO);
    }

    /** A fee refunded in this asset: more quantity at no cost. */
    public Change refundFee(BigDecimal amount) {
        return new Change(new Holding(qty.add(amount), cost), BigDecimal.ZERO);
    }

    /** The share of the cost of {@code amount}: all of it for the whole holding (or more). */
    BigDecimal costOf(BigDecimal amount) {
        if (amount.compareTo(qty) >= 0) {
            return cost;
        }
        return Decimals.roundDown(cost.multiply(amount).divide(qty, MathContext.DECIMAL128), Decimals.STORAGE_SCALE);
    }
}
