package com.cryptotrading.ledger.projection.service.impl;

import com.cryptotrading.api.ledger.PortfolioSummaryResponse;
import com.cryptotrading.common.core.money.Decimals;
import com.cryptotrading.ledger.projection.client.MarketPriceClient;
import com.cryptotrading.ledger.projection.client.PortfolioSummaryCache;
import com.cryptotrading.ledger.projection.mapper.EquitySnapshotMapper;
import com.cryptotrading.ledger.projection.mapper.PnlDailyMapper;
import com.cryptotrading.ledger.projection.mapper.PortfolioAccountMapper;
import com.cryptotrading.ledger.projection.mapper.PositionMapper;
import com.cryptotrading.ledger.projection.model.ProjectionEvent;
import com.cryptotrading.ledger.projection.model.dto.EquityCurveResponse;
import com.cryptotrading.ledger.projection.model.dto.PortfolioResponse;
import com.cryptotrading.ledger.projection.model.dto.PositionView;
import com.cryptotrading.ledger.projection.model.entity.EquityPoint;
import com.cryptotrading.ledger.projection.model.entity.Position;
import com.cryptotrading.ledger.projection.service.PortfolioQueryService;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.TreeSet;
import org.jspecify.annotations.Nullable;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.stereotype.Service;

@Service
public class PortfolioQueryServiceImpl implements PortfolioQueryService {

    private static final Logger log = LoggerFactory.getLogger(PortfolioQueryServiceImpl.class);

    /** Ranges of the equity curve. */
    public static final Map<String, Duration> RANGES =
            Map.of("1d", Duration.ofDays(1), "7d", Duration.ofDays(7), "30d", Duration.ofDays(30));

    private static final BigDecimal HUNDRED = BigDecimal.valueOf(100);

    private final PositionMapper positions;
    private final PnlDailyMapper pnl;
    private final PortfolioAccountMapper accounts;
    private final EquitySnapshotMapper snapshots;
    private final MarketPriceClient prices;
    private final PortfolioSummaryCache summaries;
    private final Clock clock;

    public PortfolioQueryServiceImpl(
            PositionMapper positions,
            PnlDailyMapper pnl,
            PortfolioAccountMapper accounts,
            EquitySnapshotMapper snapshots,
            MarketPriceClient prices,
            PortfolioSummaryCache summaries,
            ObjectProvider<Clock> clock) {
        this.positions = positions;
        this.pnl = pnl;
        this.accounts = accounts;
        this.snapshots = snapshots;
        this.prices = prices;
        this.summaries = summaries;
        this.clock = clock.getIfAvailable(Clock::systemUTC);
    }

    @Override
    public PortfolioResponse portfolio(String userId) {
        Instant now = clock.instant();
        List<Position> holdings = positions.selectHoldings(userId);
        Map<String, BigDecimal> last = prices.lastPrices(assets(holdings));
        Valuation valuation = value(holdings, last);
        LocalDate today = LocalDate.ofInstant(now, ZoneOffset.UTC);
        BigDecimal realizedToday = pnl.sumDay(userId, today);
        BigDecimal realizedTotal = pnl.sumAll(userId);
        List<PositionView> views = new ArrayList<>();
        BigDecimal unrealized = BigDecimal.ZERO;
        for (Position position : holdings) {
            String asset = Objects.requireNonNull(position.getAsset());
            BigDecimal qty = Objects.requireNonNull(position.getQty());
            BigDecimal cost = Objects.requireNonNull(position.getCost());
            @Nullable BigDecimal price = ProjectionEvent.USD.equals(asset) ? BigDecimal.ONE : last.get(asset);
            BigDecimal value = Objects.requireNonNull(valuation.values().get(asset));
            @Nullable BigDecimal pnlAmount = null;
            @Nullable BigDecimal pnlPercent = null;
            if (price != null && !ProjectionEvent.USD.equals(asset)) {
                pnlAmount = value.subtract(cost);
                unrealized = unrealized.add(pnlAmount);
                if (cost.signum() > 0) {
                    pnlPercent = pnlAmount.multiply(HUNDRED).divide(cost, 2, RoundingMode.HALF_EVEN);
                }
            } else if (price != null) {
                pnlAmount = BigDecimal.ZERO;
            }
            views.add(new PositionView(
                    asset,
                    qty,
                    Objects.requireNonNull(position.getAvgCost()),
                    cost,
                    price,
                    value,
                    share(value, valuation.equity()),
                    pnlAmount,
                    pnlPercent));
        }
        cacheSummary(userId, initialFunds(userId), valuation, today, realizedToday, now);
        return new PortfolioResponse(valuation.equity(), realizedToday, realizedTotal, unrealized, now, views);
    }

    @Override
    public PortfolioSummaryResponse summary(String userId) {
        Instant now = clock.instant();
        List<Position> holdings = positions.selectHoldings(userId);
        Valuation valuation = value(holdings, prices.lastPrices(assets(holdings)));
        LocalDate today = LocalDate.ofInstant(now, ZoneOffset.UTC);
        BigDecimal realizedToday = pnl.sumDay(userId, today);
        BigDecimal initialFunds = initialFunds(userId);
        cacheSummary(userId, initialFunds, valuation, today, realizedToday, now);
        return new PortfolioSummaryResponse(
                userId, initialFunds, valuation.equity(), realizedToday, today, now, valuation.values());
    }

    @Override
    public EquityCurveResponse equity(String userId, String range) {
        Duration length = Objects.requireNonNull(RANGES.get(range), "range");
        Instant now = clock.instant();
        List<EquityCurveResponse.Point> points = snapshots.selectSince(userId, now.minus(length)).stream()
                .map(p -> new EquityCurveResponse.Point(
                        Objects.requireNonNull(p.getTakenAt()), Objects.requireNonNull(p.getEquity())))
                .toList();
        List<Position> holdings = positions.selectHoldings(userId);
        Valuation valuation = value(holdings, prices.lastPrices(assets(holdings)));
        return new EquityCurveResponse(range, points, new EquityCurveResponse.Point(now, valuation.equity()));
    }

    @Override
    public int snapshotAll(Instant hour) {
        Map<String, BigDecimal> last = new HashMap<>();
        int written = 0;
        for (String userId : positions.selectUsersWithHoldings()) {
            try {
                List<Position> holdings = positions.selectHoldings(userId);
                Set<String> missing = new TreeSet<>(assets(holdings));
                missing.removeAll(last.keySet());
                if (!missing.isEmpty()) {
                    last.putAll(prices.lastPrices(missing));
                }
                EquityPoint point = new EquityPoint();
                point.setUserId(userId);
                point.setTakenAt(hour);
                point.setEquity(value(holdings, last).equity());
                written += snapshots.insert(point);
            } catch (RuntimeException e) {
                log.warn("Equity snapshot of user {} failed: {}", userId, e.toString());
            }
        }
        return written;
    }

    /** Values per asset (USD at 1, an asset without a price at its cost) and their sum. */
    record Valuation(Map<String, BigDecimal> values, BigDecimal equity) {}

    static Valuation value(List<Position> holdings, Map<String, BigDecimal> last) {
        Map<String, BigDecimal> values = new LinkedHashMap<>();
        BigDecimal equity = BigDecimal.ZERO;
        for (Position position : holdings) {
            String asset = Objects.requireNonNull(position.getAsset());
            BigDecimal qty = Objects.requireNonNull(position.getQty());
            @Nullable BigDecimal price = ProjectionEvent.USD.equals(asset) ? BigDecimal.ONE : last.get(asset);
            BigDecimal value = price != null
                    ? Decimals.roundDown(qty.multiply(price), Decimals.STORAGE_SCALE)
                    : Objects.requireNonNull(position.getCost());
            values.put(asset, value);
            equity = equity.add(value);
        }
        return new Valuation(values, equity);
    }

    private static BigDecimal share(BigDecimal value, BigDecimal equity) {
        if (equity.signum() <= 0) {
            return BigDecimal.ZERO;
        }
        return value.divide(equity, 4, RoundingMode.HALF_EVEN);
    }

    private static List<String> assets(List<Position> holdings) {
        return holdings.stream()
                .map(p -> Objects.requireNonNull(p.getAsset()))
                .filter(asset -> !ProjectionEvent.USD.equals(asset))
                .toList();
    }

    private BigDecimal initialFunds(String userId) {
        BigDecimal stored = accounts.selectInitialFunds(userId);
        return stored == null ? BigDecimal.ZERO : stored;
    }

    private void cacheSummary(
            String userId,
            BigDecimal initialFunds,
            Valuation valuation,
            LocalDate today,
            BigDecimal realizedToday,
            Instant now) {
        Map<String, String> fields = new LinkedHashMap<>();
        fields.put(PortfolioSummaryCache.INITIAL_FUNDS, initialFunds.toPlainString());
        fields.put(PortfolioSummaryCache.EQUITY, valuation.equity().toPlainString());
        fields.put(PortfolioSummaryCache.REALIZED_PNL_TODAY, realizedToday.toPlainString());
        fields.put(PortfolioSummaryCache.DAY, today.toString());
        fields.put(PortfolioSummaryCache.AS_OF, now.toString());
        valuation.values().forEach((asset, value) -> {
            fields.put(PortfolioSummaryCache.VALUE_PREFIX + asset, value.toPlainString());
            fields.put(
                    PortfolioSummaryCache.SHARE_PREFIX + asset,
                    share(value, valuation.equity()).toPlainString());
        });
        summaries.put(userId, fields);
    }
}
