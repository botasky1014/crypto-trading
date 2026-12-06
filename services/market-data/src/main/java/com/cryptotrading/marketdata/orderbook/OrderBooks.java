package com.cryptotrading.marketdata.orderbook;

import com.cryptotrading.alpaca.model.marketdata.PriceLevel;
import com.cryptotrading.alpaca.model.stream.OrderbookUpdate;
import com.cryptotrading.alpaca.stream.MarketDataListener;
import io.micrometer.core.instrument.MeterRegistry;
import java.time.Instant;
import java.util.Collection;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentMap;
import java.util.stream.Collectors;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

/**
 * The Leader's local order books, fed by the market data stream (design.md 5.2.4): a message with {@code r = true}
 * replaces the book, others update it. After a reconnect every book waits for the snapshot that follows the new
 * subscription (design.md 5.2.3: rebuilt in full).
 *
 * <p>Rebuilds are counted in {@code md_orderbook_rebuild_total{symbol,reason}} (reason: snapshot, check).
 */
@Component
public class OrderBooks implements MarketDataListener {

    private static final Logger log = LoggerFactory.getLogger(OrderBooks.class);

    private final ConcurrentMap<String, LocalOrderBook> books = new ConcurrentHashMap<>();
    private final MeterRegistry meters;

    public OrderBooks(MeterRegistry meters) {
        this.meters = meters;
    }

    @Override
    public void onOrderbook(OrderbookUpdate update) {
        LocalOrderBook book = books.computeIfAbsent(update.symbol(), LocalOrderBook::new);
        if (update.reset()) {
            book.replace(update.bids(), update.asks(), update.time());
            rebuilt(update.symbol(), "snapshot");
        } else if (!book.update(update.bids(), update.asks(), update.time())) {
            meters.counter("md.orderbook.updates.ignored", "symbol", update.symbol())
                    .increment();
        }
    }

    /** New connection: the old books may have missed updates; wait for the new snapshots. */
    @Override
    public void onConnected() {
        if (!books.isEmpty()) {
            log.info("Market data stream (re)connected: order books {} wait for new snapshots", books.keySet());
        }
        books.values().forEach(LocalOrderBook::invalidate);
    }

    /** Replaces a book with a snapshot from the REST API (the check found it wrong). */
    public void rebuildFrom(String symbol, List<PriceLevel> bids, List<PriceLevel> asks, Instant time) {
        books.computeIfAbsent(symbol, LocalOrderBook::new).replace(bids, asks, time);
        rebuilt(symbol, "check");
    }

    /** Keeps only the books of these symbols (subscriptions changed). */
    public void retain(Set<String> symbols) {
        books.keySet().retainAll(symbols);
    }

    /** Drops every book (no longer leader). */
    public void clear() {
        books.clear();
    }

    public Collection<LocalOrderBook> all() {
        return books.values();
    }

    /** Books that have a snapshot, by symbol. */
    public Set<String> readySymbols() {
        return books.values().stream()
                .filter(LocalOrderBook::isReady)
                .map(LocalOrderBook::symbol)
                .collect(Collectors.toUnmodifiableSet());
    }

    public Optional<LocalOrderBook> get(String symbol) {
        return Optional.ofNullable(books.get(symbol));
    }

    private void rebuilt(String symbol, String reason) {
        meters.counter("md.orderbook.rebuild", "symbol", symbol, "reason", reason)
                .increment();
        log.debug("Order book of {} rebuilt ({})", symbol, reason);
    }
}
