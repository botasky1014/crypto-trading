package com.cryptotrading.marketdata.stream;

import com.cryptotrading.alpaca.model.Symbol;
import com.cryptotrading.alpaca.model.marketdata.Bar;
import com.cryptotrading.alpaca.model.stream.MinuteBar;
import com.cryptotrading.common.leader.LeaderState;
import com.cryptotrading.common.observability.metrics.MarketMetrics;
import com.cryptotrading.marketdata.client.AlpacaBarsClient;
import com.cryptotrading.marketdata.config.MarketDataProperties;
import io.micrometer.core.instrument.MeterRegistry;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.stereotype.Component;

/**
 * Gap backfill (design.md 5.2.2): minute bars the former Leader did not send (it crashed, or nobody was leader for
 * a while) are fetched from the REST API and sent to {@code md.bars.1m} with {@code x-backfill=true}. The range
 * starts after {@code md:bars:last-ts:{symbol}} and ends with the last complete minute; the live stream sends the
 * minutes after that. Duplicates with the live stream are harmless: bars are stored and aggregated per minute.
 */
@Component
public class BarBackfill {

    private static final Logger log = LoggerFactory.getLogger(BarBackfill.class);

    private final AlpacaBarsClient alpaca;
    private final MarketDataPublisher publisher;
    private final LastBarTimes lastBarTimes;
    private final LeaderState leader;
    private final MarketDataProperties properties;
    private final MarketMetrics metrics;
    private final Clock clock;

    public BarBackfill(
            AlpacaBarsClient alpaca,
            MarketDataPublisher publisher,
            LastBarTimes lastBarTimes,
            LeaderState leader,
            MarketDataProperties properties,
            MeterRegistry meters,
            ObjectProvider<Clock> clock) {
        this.alpaca = alpaca;
        this.publisher = publisher;
        this.lastBarTimes = lastBarTimes;
        this.leader = leader;
        this.properties = properties;
        this.metrics = new MarketMetrics(meters);
        this.clock = clock.getIfAvailable(Clock::systemUTC);
    }

    /**
     * The last bar times, read before the stream starts (afterwards the live bars would move them to "now" and hide
     * the gap). Symbols without a recorded time are left out: nothing is known about them.
     */
    public Map<String, Instant> lastBarTimes(Collection<Symbol> symbols) {
        Map<String, Instant> times = new LinkedHashMap<>();
        for (Symbol symbol : symbols) {
            lastBarTimes.get(symbol.value()).ifPresent(time -> times.put(symbol.value(), time));
        }
        return times;
    }

    /** Backfills in the background, so the election thread returns at once. */
    public void startAsync(Map<String, Instant> lastTimes, long epoch) {
        if (!lastTimes.isEmpty()) {
            Thread.ofVirtual().name("bar-backfill-" + epoch).start(() -> backfill(lastTimes, epoch));
        }
    }

    /**
     * Backfills every symbol; stops when the leadership of {@code epoch} ends.
     *
     * @return bars sent per symbol
     */
    public Map<String, Integer> backfill(Map<String, Instant> lastTimes, long epoch) {
        Map<String, Integer> sent = new LinkedHashMap<>();
        for (Map.Entry<String, Instant> entry : lastTimes.entrySet()) {
            try {
                sent.put(entry.getKey(), backfill(entry.getKey(), entry.getValue(), epoch));
            } catch (RuntimeException e) {
                log.warn("Backfill of {} failed: {}", entry.getKey(), e.toString());
            }
        }
        return sent;
    }

    private int backfill(String symbol, Instant lastBar, long epoch) {
        // The newest complete minute; its bar is due from the stream only if it ended after the stream started.
        Instant end = clock.instant().truncatedTo(ChronoUnit.MINUTES).minus(Duration.ofMinutes(1));
        Instant start = lastBar.plus(Duration.ofMinutes(1));
        Instant earliest = end.minus(properties.getBars().getBackfillMax());
        if (start.isBefore(earliest)) {
            log.warn("Gap of {} since {} exceeds the backfill limit; backfilling from {}", symbol, lastBar, earliest);
            start = earliest;
        }
        if (start.isAfter(end)) {
            return 0;
        }
        List<Bar> bars = alpaca.minuteBars(Symbol.parse(symbol), start, end);
        int sent = 0;
        for (Bar bar : bars) {
            if (leader.epoch().orElse(-1) != epoch) {
                log.info("Backfill of {} stopped: the leadership of epoch {} ended", symbol, epoch);
                break;
            }
            if (publisher.publishBackfilledBar(new MinuteBar(
                    symbol,
                    bar.time(),
                    bar.open(),
                    bar.high(),
                    bar.low(),
                    bar.close(),
                    bar.volume(),
                    bar.tradeCount(),
                    bar.vwap()))) {
                sent++;
            }
        }
        metrics.backfillBars(symbol, sent);
        log.info("Backfilled {} minute bars of {} ({} to {})", sent, symbol, start, end);
        return sent;
    }
}
