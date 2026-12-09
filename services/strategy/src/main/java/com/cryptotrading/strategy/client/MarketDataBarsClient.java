package com.cryptotrading.strategy.client;

import com.cryptotrading.api.marketdata.BarResponse;
import com.cryptotrading.api.marketdata.MarketDataInternalApi;
import com.cryptotrading.common.web.client.InternalHttpClients;
import com.cryptotrading.strategy.model.dto.BarData;
import com.cryptotrading.strategy.model.enums.BarTimeframe;
import java.time.Clock;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import org.jspecify.annotations.Nullable;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Component;

/**
 * market-data's bar history (design.md 5.7.2, 7.2; P7-T05) with strategy's service client token (svc-strategy,
 * internal.market-data): the bars an instance missed since its snapshot, or its warm-up bars. Throws whatever the call
 * throws (RestClientException, no market-data instance, no token).
 */
@Component
public class MarketDataBarsClient {

    private final MarketDataInternalApi marketData;
    private final Clock clock;

    @Autowired
    public MarketDataBarsClient(InternalHttpClients clients, Clock clock) {
        this(clients.create(MarketDataInternalApi.class, MarketDataInternalApi.SERVICE), clock);
    }

    MarketDataBarsClient(MarketDataInternalApi marketData, Clock clock) {
        this.marketData = marketData;
        this.clock = clock;
    }

    /**
     * Bars that start at or after {@code from}, oldest first, up to now. The API returns the latest bars of a range,
     * so a long gap is read in windows of {@value MarketDataInternalApi#MAX_BARS} bars.
     */
    public List<BarData> since(String symbol, BarTimeframe timeframe, Instant from) {
        List<BarData> bars = new ArrayList<>();
        Instant now = clock.instant();
        Instant cursor = from;
        while (cursor.isBefore(now)) {
            Instant windowEnd = cursor.plus(timeframe.length().multipliedBy(MarketDataInternalApi.MAX_BARS));
            // The last window ends at market-data's own "now" (no `to`), so the open bar is included.
            @Nullable Instant to = windowEnd.isBefore(now) ? windowEnd : null;
            for (BarResponse bar :
                    marketData.bars(path(symbol), timeframe.code(), cursor, to, MarketDataInternalApi.MAX_BARS)) {
                bars.add(toData(symbol, timeframe, bar));
            }
            if (to == null) {
                break;
            }
            cursor = to;
        }
        return bars;
    }

    /** The latest {@code count} bars (at most {@value MarketDataInternalApi#MAX_BARS}), oldest first. */
    public List<BarData> latest(String symbol, BarTimeframe timeframe, int count) {
        int limit = Math.min(Math.max(count, 1), MarketDataInternalApi.MAX_BARS);
        return marketData.bars(path(symbol), timeframe.code(), null, null, limit).stream()
                .map(bar -> toData(symbol, timeframe, bar))
                .toList();
    }

    /** {@code BTC/USD} → {@code BTC-USD}. */
    static String path(String symbol) {
        return symbol.replace('/', '-');
    }

    private static BarData toData(String symbol, BarTimeframe timeframe, BarResponse bar) {
        return new BarData(symbol, timeframe, bar.time(), bar.open(), bar.high(), bar.low(), bar.close(), bar.volume());
    }
}
