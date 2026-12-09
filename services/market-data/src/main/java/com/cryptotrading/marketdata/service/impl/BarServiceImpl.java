package com.cryptotrading.marketdata.service.impl;

import com.cryptotrading.api.marketdata.BarResponse;
import com.cryptotrading.api.marketdata.MarketDataInternalApi;
import com.cryptotrading.common.core.error.BusinessException;
import com.cryptotrading.events.marketdata.Bar;
import com.cryptotrading.events.marketdata.Timeframe;
import com.cryptotrading.marketdata.converter.BarConverter;
import com.cryptotrading.marketdata.exception.MarketDataErrorCode;
import com.cryptotrading.marketdata.mapper.BarMapper;
import com.cryptotrading.marketdata.model.entity.MarketBar;
import com.cryptotrading.marketdata.model.enums.BarTimeframe;
import com.cryptotrading.marketdata.service.BarService;
import java.math.BigDecimal;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import org.jspecify.annotations.Nullable;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.stereotype.Service;

@Service
public class BarServiceImpl implements BarService {

    static final int DEFAULT_LIMIT = 500;
    static final int MAX_LIMIT = MarketDataInternalApi.MAX_BARS;
    static final Set<Timeframe> AGGREGATED = Set.of(Timeframe.M5, Timeframe.M15, Timeframe.H1);

    private final BarMapper mapper;
    private final BarConverter converter;
    private final Symbols symbols;
    private final Clock clock;

    public BarServiceImpl(BarMapper mapper, BarConverter converter, Symbols symbols, ObjectProvider<Clock> clock) {
        this.mapper = mapper;
        this.converter = converter;
        this.symbols = symbols;
        this.clock = clock.getIfAvailable(Clock::systemUTC);
    }

    @Override
    public void storeMinuteBar(Bar bar) {
        if (bar.getTimeframe() == Timeframe.M1) {
            mapper.upsertMinute(toRow(bar));
        }
    }

    @Override
    public void storeAggregatedBar(Bar bar) {
        if (AGGREGATED.contains(bar.getTimeframe())) {
            mapper.upsertAggregated(toRow(bar));
        }
    }

    @Override
    public List<BarResponse> history(
            String pathSymbol,
            String timeframe,
            @Nullable Instant from,
            @Nullable Instant to,
            @Nullable Integer limit) {
        String symbol = symbols.known(pathSymbol);
        BarTimeframe tf = BarTimeframe.fromCode(timeframe)
                .orElseThrow(() -> new BusinessException(
                        MarketDataErrorCode.INVALID_TIMEFRAME, "tf must be one of 1m, 5m, 15m, 1h, 1d"));
        int count = limit == null ? DEFAULT_LIMIT : limit;
        if (count < 1 || count > MAX_LIMIT) {
            throw new BusinessException(
                    MarketDataErrorCode.INVALID_TIME_RANGE, "limit must be between 1 and " + MAX_LIMIT);
        }
        Instant end = to == null ? clock.instant() : to;
        Instant start = from == null ? end.minus(tf.length().multipliedBy(count)) : from;
        if (!start.isBefore(end)) {
            throw new BusinessException(MarketDataErrorCode.INVALID_TIME_RANGE, "from must be before to");
        }
        List<MarketBar> newestFirst = switch (tf) {
            case M1 -> mapper.selectMinutes(symbol, start, end, count);
            case D1 -> mapper.selectDays(symbol, start, end, count);
            default -> mapper.selectAggregated(symbol, tf.code(), start, end, count);
        };
        List<BarResponse> bars =
                new ArrayList<>(newestFirst.stream().map(converter::toResponse).toList());
        Collections.reverse(bars);
        return bars;
    }

    @Override
    public Optional<BigDecimal> referencePrice24h(String symbol, Instant at) {
        Instant dayBefore = at.minus(Duration.ofHours(24));
        BigDecimal close = mapper.selectCloseAtOrBefore(symbol, dayBefore);
        return Optional.ofNullable(close != null ? close : mapper.selectFirstOpenAfter(symbol, dayBefore));
    }

    private static MarketBar toRow(Bar bar) {
        MarketBar row = new MarketBar();
        row.setSymbol(bar.getSymbol());
        row.setTimeframe(BarTimeframe.fromEvent(bar.getTimeframe()).code());
        row.setStartTime(bar.getStartTime());
        row.setOpen(bar.getOpen());
        row.setHigh(bar.getHigh());
        row.setLow(bar.getLow());
        row.setClose(bar.getClose());
        row.setVolume(bar.getVolume());
        row.setVwap(bar.getVwap());
        row.setTradeCount(bar.getTradeCount());
        return row;
    }
}
