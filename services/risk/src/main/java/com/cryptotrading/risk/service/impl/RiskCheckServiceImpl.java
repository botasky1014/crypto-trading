package com.cryptotrading.risk.service.impl;

import com.cryptotrading.common.core.money.Decimals;
import com.cryptotrading.common.observability.logging.LogFields;
import com.cryptotrading.risk.config.RiskProperties;
import com.cryptotrading.risk.model.dto.AssetRules;
import com.cryptotrading.risk.model.dto.CheckResult;
import com.cryptotrading.risk.model.dto.OrderCheck;
import com.cryptotrading.risk.model.dto.PortfolioSnapshot;
import com.cryptotrading.risk.model.enums.AssetStatus;
import com.cryptotrading.risk.model.enums.OrderSide;
import com.cryptotrading.risk.model.enums.OrderSource;
import com.cryptotrading.risk.model.enums.OrderType;
import com.cryptotrading.risk.model.enums.RiskRule;
import com.cryptotrading.risk.service.AssetRulesService;
import com.cryptotrading.risk.service.DeadlineExceededException;
import com.cryptotrading.risk.service.MarketPriceService;
import com.cryptotrading.risk.service.OrderRateService;
import com.cryptotrading.risk.service.PortfolioService;
import com.cryptotrading.risk.service.RiskCheckService;
import java.math.BigDecimal;
import java.math.MathContext;
import java.math.RoundingMode;
import java.util.Optional;
import java.util.function.BooleanSupplier;
import org.jspecify.annotations.Nullable;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;

/**
 * The rules of design.md 5.5, checked in order; the first failing rule rejects the order. Balance sufficiency is
 * not checked here (ledger decides it atomically when freezing).
 *
 * <p>Prices: a limit order is valued at its limit price; a market order at the reference price ({@link
 * MarketPriceService}). Without a reference price a market order's amount is unknown: R02's amount minimums and
 * R03 cannot judge it and pass, and R04 rejects it. RESET orders skip R04, so a reset sell goes through without
 * a price.
 */
@Service
class RiskCheckServiceImpl implements RiskCheckService {

    private static final Logger log = LoggerFactory.getLogger(RiskCheckServiceImpl.class);

    private static final String QUOTE_SUFFIX = "/USD";

    private final AssetRulesService assetRules;
    private final MarketPriceService prices;
    private final OrderRateService orderRate;
    private final PortfolioService portfolio;
    private final RiskProperties properties;

    RiskCheckServiceImpl(
            AssetRulesService assetRules,
            MarketPriceService prices,
            OrderRateService orderRate,
            PortfolioService portfolio,
            RiskProperties properties) {
        this.assetRules = assetRules;
        this.prices = prices;
        this.orderRate = orderRate;
        this.portfolio = portfolio;
        this.properties = properties;
    }

    @Override
    public CheckResult check(OrderCheck order, BooleanSupplier expired) {
        try (var user = LogFields.userId(order.userId())) {
            return check(order, new Context(order, expired));
        }
    }

    private CheckResult check(OrderCheck order, Context context) {
        CheckResult result = run(context);
        if (result.passed()) {
            // One line per order, in the trace of the placing request (P8-T03).
            log.info(
                    "Order of user {} for {} {} {} passed the risk checks",
                    order.userId(),
                    order.side(),
                    order.type(),
                    order.symbol());
        } else {
            log.info(
                    "Order of user {} for {} rejected by {}: {}",
                    order.userId(),
                    order.symbol(),
                    result.rule(),
                    result.message());
        }
        return result;
    }

    private CheckResult run(Context context) {
        OrderCheck order = context.order;
        // R01
        context.beforeRule(RiskRule.R01);
        Optional<AssetRules> found = assetRules.find(order.symbol());
        if (found.isEmpty()) {
            return CheckResult.reject(RiskRule.R01, "Unknown symbol " + order.symbol());
        }
        AssetRules asset = found.get();
        if (asset.status() != AssetStatus.ACTIVE) {
            return CheckResult.reject(RiskRule.R01, order.symbol() + " is not tradable (" + asset.status() + ")");
        }
        CheckResult result = checkPrecision(context, asset);
        if (result.passed()) {
            result = checkMaxNotional(context);
        }
        if (!result.passed() || order.source() == OrderSource.RESET) {
            return result;
        }
        result = checkPriceDeviation(context);
        if (result.passed()) {
            result = checkOrderRate(context);
        }
        if (result.passed()) {
            result = checkPortfolio(context);
        }
        return result;
    }

    /** R02: quantity, price and amount match the pair's steps and minimums. */
    private CheckResult checkPrecision(Context context, AssetRules asset) {
        context.beforeRule(RiskRule.R02);
        OrderCheck order = context.order;
        BigDecimal qty = order.qty();
        if (qty != null) {
            if (!Decimals.isPositive(qty)) {
                return CheckResult.reject(RiskRule.R02, "Quantity must be positive: " + plain(qty));
            }
            if (!Decimals.isMultipleOf(qty, asset.qtyIncrement())) {
                return CheckResult.reject(
                        RiskRule.R02,
                        "Quantity " + plain(qty) + " is not a multiple of " + plain(asset.qtyIncrement()));
            }
        }
        BigDecimal notional = order.notional();
        if (notional != null && !Decimals.isPositive(notional)) {
            return CheckResult.reject(RiskRule.R02, "Notional must be positive: " + plain(notional));
        }
        BigDecimal limitPrice = order.limitPrice();
        if (limitPrice != null) {
            if (!Decimals.isPositive(limitPrice)) {
                return CheckResult.reject(RiskRule.R02, "Limit price must be positive: " + plain(limitPrice));
            }
            if (!Decimals.isMultipleOf(limitPrice, asset.priceIncrement())) {
                return CheckResult.reject(
                        RiskRule.R02,
                        "Limit price " + plain(limitPrice) + " is not a multiple of " + plain(asset.priceIncrement()));
            }
        }
        BigDecimal estimatedQty = context.estimatedQty();
        if (estimatedQty != null && Decimals.lt(estimatedQty, asset.minOrderSize())) {
            return CheckResult.reject(
                    RiskRule.R02,
                    "Quantity " + plain(estimatedQty) + " is below the minimum " + plain(asset.minOrderSize()));
        }
        BigDecimal amount = context.amount();
        BigDecimal minBuy = asset.minOrderNotional() != null && Decimals.isPositive(asset.minOrderNotional())
                ? asset.minOrderNotional()
                : properties.getMinBuyNotional();
        if (order.side() == OrderSide.BUY && amount != null && Decimals.lt(amount, minBuy)) {
            return CheckResult.reject(
                    RiskRule.R02,
                    "Buy amount " + plain(amount) + " USD is below the minimum " + plain(minBuy) + " USD");
        }
        return CheckResult.pass();
    }

    /** R03: the order amount stays within Alpaca's limit. */
    private CheckResult checkMaxNotional(Context context) {
        context.beforeRule(RiskRule.R03);
        BigDecimal amount = context.amount();
        BigDecimal max = properties.getMaxOrderNotional();
        if (amount != null && Decimals.gt(amount, max)) {
            return CheckResult.reject(
                    RiskRule.R03, "Order amount " + plain(amount) + " USD exceeds " + plain(max) + " USD");
        }
        return CheckResult.pass();
    }

    /** R04: a limit price close to the reference price; a market order needs a reference price at all. */
    private CheckResult checkPriceDeviation(Context context) {
        context.beforeRule(RiskRule.R04);
        OrderCheck order = context.order;
        BigDecimal reference = context.referencePrice();
        if (order.type() == OrderType.MARKET) {
            return reference == null
                    ? CheckResult.reject(
                            RiskRule.R04, "NO_REFERENCE_PRICE: no last price or order book for " + order.symbol())
                    : CheckResult.pass();
        }
        BigDecimal limitPrice = order.limitPrice();
        if (reference == null || limitPrice == null) {
            // No market data yet: the limit price is the only price there is.
            return CheckResult.pass();
        }
        BigDecimal deviation = limitPrice.subtract(reference).abs().divide(reference, MathContext.DECIMAL64);
        BigDecimal max = properties.getMaxPriceDeviation();
        if (Decimals.gt(deviation, max)) {
            return CheckResult.reject(
                    RiskRule.R04,
                    "Limit price " + plain(limitPrice) + " deviates "
                            + percent(deviation) + " from the reference price " + plain(reference)
                            + " (max " + percent(max) + ")");
        }
        return CheckResult.pass();
    }

    /** R05: orders of the user in the sliding minute, this one included. */
    private CheckResult checkOrderRate(Context context) {
        context.beforeRule(RiskRule.R05);
        long count = orderRate.recordAndCount(context.order.userId());
        int max = properties.getMaxOrdersPerMinute();
        if (count > max) {
            return CheckResult.reject(RiskRule.R05, count + " orders in the last minute exceed the limit of " + max);
        }
        return CheckResult.pass();
    }

    /** R06 and R07, each behind its switch and only for buys. */
    private CheckResult checkPortfolio(Context context) {
        RiskProperties.RatioRule lossLimit = properties.getDailyLossLimit();
        RiskProperties.RatioRule concentration = properties.getConcentrationLimit();
        OrderCheck order = context.order;
        // Both only limit buys (user decision 2026-12-09 for R06): after the loss limit the user can still sell.
        boolean buy = order.side() == OrderSide.BUY;
        boolean lossLimitApplies = lossLimit.isEnabled() && buy;
        boolean concentrationApplies = concentration.isEnabled() && buy;
        if (!lossLimitApplies && !concentrationApplies) {
            return CheckResult.pass();
        }
        context.beforeRule(RiskRule.R06);
        Optional<PortfolioSnapshot> found = portfolio.find(order.userId());
        if (found.isEmpty()) {
            log.debug("No portfolio figures for user {}: R06 / R07 not applied", order.userId());
            return CheckResult.pass();
        }
        PortfolioSnapshot snapshot = found.get();
        if (lossLimitApplies) {
            BigDecimal limit = snapshot.initialFunds().multiply(lossLimit.getRatio());
            if (Decimals.isPositive(snapshot.initialFunds()) && Decimals.ge(snapshot.realizedLossToday(), limit)) {
                return CheckResult.reject(
                        RiskRule.R06,
                        "Realized loss today " + plain(snapshot.realizedLossToday()) + " USD reached "
                                + percent(lossLimit.getRatio()) + " of the initial funds");
            }
        }
        if (concentrationApplies) {
            context.beforeRule(RiskRule.R07);
            BigDecimal amount = context.amount();
            if (amount != null && Decimals.isPositive(snapshot.totalValue())) {
                String asset = baseAsset(order.symbol());
                BigDecimal share =
                        snapshot.valueOf(asset).add(amount).divide(snapshot.totalValue(), MathContext.DECIMAL64);
                if (Decimals.gt(share, concentration.getRatio())) {
                    return CheckResult.reject(
                            RiskRule.R07,
                            asset + " would be " + percent(share) + " of the assets (max "
                                    + percent(concentration.getRatio()) + ")");
                }
            }
        }
        return CheckResult.pass();
    }

    private static String baseAsset(String symbol) {
        return symbol.endsWith(QUOTE_SUFFIX) ? symbol.substring(0, symbol.length() - QUOTE_SUFFIX.length()) : symbol;
    }

    private static String percent(BigDecimal ratio) {
        return plain(ratio.movePointRight(2).setScale(2, RoundingMode.HALF_UP)) + "%";
    }

    private static String plain(BigDecimal value) {
        return value.stripTrailingZeros().toPlainString();
    }

    /** One check: the order, the deadline, and the reference price read at most once. */
    private final class Context {

        private final OrderCheck order;
        private final BooleanSupplier expired;
        private boolean priceLoaded;
        private @Nullable BigDecimal referencePrice;

        Context(OrderCheck order, BooleanSupplier expired) {
            this.order = order;
            this.expired = expired;
        }

        void beforeRule(RiskRule rule) {
            if (expired.getAsBoolean()) {
                throw new DeadlineExceededException("Deadline exceeded before " + rule);
            }
        }

        @Nullable
        BigDecimal referencePrice() {
            if (!priceLoaded) {
                referencePrice =
                        prices.referencePrice(order.symbol(), order.side()).orElse(null);
                priceLoaded = true;
            }
            return referencePrice;
        }

        /** The price the order is valued at: its limit price, or for a market order the reference price. */
        @Nullable
        BigDecimal valuationPrice() {
            return order.type() == OrderType.LIMIT && order.limitPrice() != null
                    ? order.limitPrice()
                    : referencePrice();
        }

        /** Amount in USD, or null when a market order by quantity has no reference price. */
        @Nullable
        BigDecimal amount() {
            BigDecimal notional = order.notional();
            if (notional != null) {
                return notional;
            }
            BigDecimal qty = order.qty();
            BigDecimal price = valuationPrice();
            return qty == null || price == null ? null : qty.multiply(price);
        }

        /** Quantity, estimated from the amount for an order by notional; null when it cannot be estimated. */
        @Nullable
        BigDecimal estimatedQty() {
            BigDecimal qty = order.qty();
            if (qty != null) {
                return qty;
            }
            BigDecimal notional = order.notional();
            BigDecimal price = valuationPrice();
            return notional == null || price == null || !Decimals.isPositive(price)
                    ? null
                    : notional.divide(price, MathContext.DECIMAL64);
        }
    }
}
