package com.cryptotrading.marketdata.controller;

import com.cryptotrading.marketdata.model.dto.BarResponse;
import com.cryptotrading.marketdata.model.dto.MarketSnapshotResponse;
import com.cryptotrading.marketdata.service.BarService;
import com.cryptotrading.marketdata.service.MarketSnapshotService;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.Parameter;
import io.swagger.v3.oas.annotations.tags.Tag;
import java.time.Instant;
import java.util.List;
import org.jspecify.annotations.Nullable;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/** Market data of one pair (design.md 7.1). {@code symbol} is in path format, e.g. {@code BTC-USD}. */
@RestController
@RequestMapping("/api/market/{symbol}")
@Tag(name = "market", description = "Bars and the latest state of a trading pair")
public class MarketController {

    private final BarService bars;
    private final MarketSnapshotService snapshots;

    public MarketController(BarService bars, MarketSnapshotService snapshots) {
        this.bars = bars;
        this.snapshots = snapshots;
    }

    @GetMapping("/bars")
    @Operation(summary = "Bars, oldest first: the latest `limit` bars that start in [from, to)")
    public List<BarResponse> bars(
            @PathVariable String symbol,
            @Parameter(description = "Bar length: 1m, 5m, 15m, 1h or 1d") @RequestParam(defaultValue = "1m") String tf,
            @Parameter(description = "Inclusive start (ISO-8601); default: limit bars before `to`")
                    @RequestParam(required = false)
                    @Nullable
                    Instant from,
            @Parameter(description = "Exclusive end (ISO-8601); default: now") @RequestParam(required = false) @Nullable
                    Instant to,
            @Parameter(description = "At most this many bars, 1 to 1500; default 500")
                    @RequestParam(required = false)
                    @Nullable
                    Integer limit) {
        return bars.history(symbol, tf, from, to, limit);
    }

    @GetMapping("/snapshot")
    @Operation(summary = "Last price, 24-hour change and the best order book levels")
    public MarketSnapshotResponse snapshot(@PathVariable String symbol) {
        return snapshots.snapshot(symbol);
    }
}
