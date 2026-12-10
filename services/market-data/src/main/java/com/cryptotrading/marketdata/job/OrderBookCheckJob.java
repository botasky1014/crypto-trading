package com.cryptotrading.marketdata.job;

import com.cryptotrading.alpaca.model.Symbol;
import com.cryptotrading.alpaca.model.marketdata.Orderbook;
import com.cryptotrading.common.leader.LeaderOnly;
import com.cryptotrading.common.observability.metrics.MarketMetrics;
import com.cryptotrading.marketdata.client.AlpacaOrderbookClient;
import com.cryptotrading.marketdata.config.MarketDataProperties;
import com.cryptotrading.marketdata.orderbook.LocalOrderBook;
import com.cryptotrading.marketdata.orderbook.OrderBookComparison;
import com.cryptotrading.marketdata.orderbook.OrderBooks;
import io.micrometer.core.instrument.MeterRegistry;
import java.time.Clock;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import net.javacrumbs.shedlock.core.LockConfiguration;
import net.javacrumbs.shedlock.core.LockingTaskExecutor;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/**
 * Order book check (design.md 5.2.4), every {@code market-data.orderbook.check-interval} (5 minutes): compares the
 * best {@code check-depth} levels of each local book with Alpaca's REST snapshot; a book that differs more than
 * {@code check-max-mismatch} (or is crossed) is counted in {@code md_orderbook_check_failed_total{symbol}} and
 * rebuilt from the REST snapshot.
 *
 * <p>Only the Leader has local books, so the job runs on the Leader ({@link LeaderOnly}); the ShedLock lock
 * {@value #LOCK_NAME} additionally keeps two instances from checking at once while the leadership changes.
 */
@Component
public class OrderBookCheckJob {

    private static final Logger log = LoggerFactory.getLogger(OrderBookCheckJob.class);

    static final String LOCK_NAME = "orderbook-check";
    static final Duration LOCK_AT_MOST_FOR = Duration.ofMinutes(2);

    private final OrderBooks books;
    private final AlpacaOrderbookClient alpaca;
    private final LockingTaskExecutor lockingTaskExecutor;
    private final MarketDataProperties properties;
    private final MarketMetrics metrics;
    private final Clock clock;

    public OrderBookCheckJob(
            OrderBooks books,
            AlpacaOrderbookClient alpaca,
            LockingTaskExecutor lockingTaskExecutor,
            MarketDataProperties properties,
            MeterRegistry meters,
            ObjectProvider<Clock> clock) {
        this.books = books;
        this.alpaca = alpaca;
        this.lockingTaskExecutor = lockingTaskExecutor;
        this.properties = properties;
        this.metrics = new MarketMetrics(meters);
        this.clock = clock.getIfAvailable(Clock::systemUTC);
    }

    @Scheduled(
            fixedDelayString = "${market-data.orderbook.check-interval:5m}",
            initialDelayString = "${market-data.orderbook.check-interval:5m}")
    @LeaderOnly
    public void scheduledCheck() {
        try {
            lockingTaskExecutor.executeWithLock(
                    (Runnable) this::checkAll,
                    new LockConfiguration(clock.instant(), LOCK_NAME, LOCK_AT_MOST_FOR, Duration.ZERO));
        } catch (RuntimeException e) {
            log.warn("Order book check failed: {}", e.toString());
        }
    }

    /**
     * Checks every book that has a snapshot.
     *
     * @return the symbols whose books were rebuilt
     */
    public List<String> checkAll() {
        Set<String> symbols = books.readySymbols();
        if (symbols.isEmpty()) {
            return List.of();
        }
        Map<String, Orderbook> remote =
                alpaca.latest(symbols.stream().map(Symbol::parse).toList());
        int depth = properties.getOrderbook().getCheckDepth();
        double maxMismatch = properties.getOrderbook().getCheckMaxMismatch();
        List<String> rebuilt = new ArrayList<>();
        for (String symbol : symbols) {
            Orderbook snapshot = remote.get(symbol);
            LocalOrderBook book = books.get(symbol).orElse(null);
            if (snapshot == null || book == null) {
                continue;
            }
            OrderBookComparison comparison =
                    OrderBookComparison.of(book.top(depth), snapshot.bids(), snapshot.asks(), depth);
            if (comparison.exceeds(maxMismatch)) {
                metrics.orderBookCheckFailed(symbol);
                log.warn(
                        "Order book of {} differs from Alpaca's ({}); rebuilding it from the REST snapshot",
                        symbol,
                        comparison);
                books.rebuildFrom(symbol, snapshot.bids(), snapshot.asks(), snapshot.time());
                rebuilt.add(symbol);
            }
        }
        log.info("Order book check: {} books, {} rebuilt {}", symbols.size(), rebuilt.size(), rebuilt);
        return rebuilt;
    }
}
