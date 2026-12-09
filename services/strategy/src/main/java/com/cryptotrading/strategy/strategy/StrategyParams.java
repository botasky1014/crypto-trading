package com.cryptotrading.strategy.strategy;

import com.cryptotrading.common.core.money.Decimals;
import com.cryptotrading.strategy.model.dto.PairRules;
import com.cryptotrading.strategy.model.dto.ParamViolation;
import com.cryptotrading.strategy.model.enums.StrategyType;
import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import tools.jackson.databind.JsonNode;

/**
 * The parameter rules a JSON Schema cannot express (user decision 2026-12-09): order between fields and the pair's
 * own limits. Runs only on parameters that already passed the schema, so every field exists and has its type.
 *
 * <ul>
 *   <li>Amounts (MA_CROSS, DCA): at least the pair's minimum order value (10 USD when it has none), at most
 *       200,000 USD (risk R03).
 *   <li>MA_CROSS: the fast period is shorter than the slow one.
 *   <li>GRID: 0 &lt; lower &lt; upper, both multiples of the price increment, a step of at least one increment; the
 *       quantity per grid at least the minimum order size and a multiple of the quantity increment, its value at
 *       the lower price at least the minimum order value and at the upper price at most 200,000 USD.
 *   <li>DCA: the interval is one {@code strategy.yaml} allows.
 * </ul>
 */
public final class StrategyParams {

    /** Largest order value (USD), as risk R03. */
    public static final BigDecimal MAX_NOTIONAL = new BigDecimal("200000");

    /** Minimum order value when the pair has none (Alpaca rejects smaller buys). */
    public static final BigDecimal DEFAULT_MIN_NOTIONAL = BigDecimal.TEN;

    private StrategyParams() {}

    public static List<ParamViolation> check(
            StrategyType type, JsonNode params, PairRules pair, Collection<String> dcaIntervals) {
        List<ParamViolation> violations = new ArrayList<>();
        switch (type) {
            case MA_CROSS -> {
                if (params.get("fastPeriod").asInt() >= params.get("slowPeriod").asInt()) {
                    violations.add(new ParamViolation("slowPeriod", "greaterThanFast"));
                }
                checkAmount(decimal(params, "amount"), pair, violations);
            }
            case GRID -> checkGrid(params, pair, violations);
            case DCA -> {
                if (!dcaIntervals.contains(params.get("interval").asString())) {
                    violations.add(new ParamViolation("interval", "notAllowed"));
                }
                checkAmount(decimal(params, "amount"), pair, violations);
            }
        }
        return violations;
    }

    /** The pair's minimum order value, or 10 USD. */
    public static BigDecimal minNotional(PairRules pair) {
        BigDecimal min = pair.minOrderNotional();
        return min == null || min.signum() <= 0 ? DEFAULT_MIN_NOTIONAL : min;
    }

    private static void checkAmount(BigDecimal amount, PairRules pair, List<ParamViolation> violations) {
        if (Decimals.lt(amount, minNotional(pair))) {
            violations.add(new ParamViolation("amount", "minNotional"));
        } else if (Decimals.gt(amount, MAX_NOTIONAL)) {
            violations.add(new ParamViolation("amount", "maxNotional"));
        }
    }

    private static void checkGrid(JsonNode params, PairRules pair, List<ParamViolation> violations) {
        BigDecimal lower = decimal(params, "lowerPrice");
        BigDecimal upper = decimal(params, "upperPrice");
        BigDecimal qty = decimal(params, "qtyPerGrid");
        int grids = params.get("gridCount").asInt();
        if (lower.signum() <= 0) {
            violations.add(new ParamViolation("lowerPrice", "positive"));
        } else if (!Decimals.isMultipleOf(lower, pair.priceIncrement())) {
            violations.add(new ParamViolation("lowerPrice", "priceIncrement"));
        }
        if (!Decimals.gt(upper, lower)) {
            violations.add(new ParamViolation("upperPrice", "greaterThanLower"));
        } else if (!Decimals.isMultipleOf(upper, pair.priceIncrement())) {
            violations.add(new ParamViolation("upperPrice", "priceIncrement"));
        } else if (Decimals.lt(upper.subtract(lower), pair.priceIncrement().multiply(BigDecimal.valueOf(grids)))) {
            violations.add(new ParamViolation("gridCount", "stepTooSmall"));
        }
        if (Decimals.lt(qty, pair.minOrderSize())) {
            violations.add(new ParamViolation("qtyPerGrid", "minOrderSize"));
        } else if (!Decimals.isMultipleOf(qty, pair.qtyIncrement())) {
            violations.add(new ParamViolation("qtyPerGrid", "qtyIncrement"));
        } else if (lower.signum() > 0 && Decimals.lt(qty.multiply(lower), minNotional(pair))) {
            violations.add(new ParamViolation("qtyPerGrid", "minNotional"));
        } else if (Decimals.gt(qty.multiply(upper), MAX_NOTIONAL)) {
            violations.add(new ParamViolation("qtyPerGrid", "maxNotional"));
        }
    }

    private static BigDecimal decimal(JsonNode params, String field) {
        return new BigDecimal(params.get(field).asString());
    }
}
