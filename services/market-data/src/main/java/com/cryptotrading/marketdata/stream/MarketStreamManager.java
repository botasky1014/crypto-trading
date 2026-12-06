package com.cryptotrading.marketdata.stream;

import com.cryptotrading.alpaca.model.Symbol;
import com.cryptotrading.alpaca.stream.MarketDataStream;
import com.cryptotrading.common.leader.LeaderGrantedEvent;
import com.cryptotrading.common.leader.LeaderRevokedEvent;
import com.cryptotrading.marketdata.config.MarketDataProperties;
import com.cryptotrading.marketdata.orderbook.OrderBooks;
import java.time.Instant;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.context.properties.bind.Bindable;
import org.springframework.boot.context.properties.bind.Binder;
import org.springframework.cloud.context.environment.EnvironmentChangeEvent;
import org.springframework.context.event.EventListener;
import org.springframework.core.env.Environment;
import org.springframework.stereotype.Component;

/**
 * The Alpaca market data stream follows the leadership (design.md 5.2.2, A1: one connection per key): opened
 * when this instance becomes leader, closed when it stops being leader (on a graceful shutdown before the lock is
 * released). The subscribed symbols are {@code market-data.subscriptions}; a change in Nacos is applied as a
 * difference ({@code subscribe} / {@code unsubscribe}) on the open connection.
 */
@Component
public class MarketStreamManager {

    private static final Logger log = LoggerFactory.getLogger(MarketStreamManager.class);

    private final MarketDataStream stream;
    private final LastPriceWriter lastPrices;
    private final OrderBooks orderBooks;
    private final BarBackfill backfill;
    private final Environment environment;

    public MarketStreamManager(
            MarketDataStream stream,
            MarketDataPublisher publisher,
            OrderBooks orderBooks,
            LastPriceWriter lastPrices,
            BarBackfill backfill,
            Environment environment) {
        this.stream = stream;
        this.lastPrices = lastPrices;
        this.orderBooks = orderBooks;
        this.backfill = backfill;
        this.environment = environment;
        stream.addListener(publisher);
        stream.addListener(orderBooks);
    }

    @EventListener
    public void onLeaderGranted(LeaderGrantedEvent event) {
        Set<Symbol> symbols = subscriptions();
        // Before the stream starts: its first bars would move the last bar times past the gap.
        Map<String, Instant> lastBars = backfill.lastBarTimes(symbols);
        stream.setSymbols(symbols);
        stream.start();
        backfill.startAsync(lastBars, event.epoch());
        log.info("Market data stream opened for {} (leader epoch {})", stream.symbols(), event.epoch());
    }

    @EventListener
    public void onLeaderRevoked(LeaderRevokedEvent event) {
        stream.stop();
        lastPrices.clear();
        orderBooks.clear();
        log.info("Market data stream closed (leader epoch {} ended)", event.epoch());
    }

    /** Nacos changed {@code market-data.yaml}: subscribe / unsubscribe the difference. */
    @EventListener
    public void onEnvironmentChange(EnvironmentChangeEvent event) {
        boolean subscriptionsChanged = event.getKeys().stream()
                .anyMatch(key -> key.startsWith(MarketDataProperties.PREFIX + ".subscriptions"));
        if (subscriptionsChanged) {
            Set<Symbol> symbols = subscriptions();
            log.info("Subscriptions changed: {}", symbols);
            // Stored when not connected; only the difference is sent when connected.
            stream.setSymbols(symbols);
            orderBooks.retain(symbols.stream().map(Symbol::value).collect(Collectors.toSet()));
        }
    }

    /**
     * The configured symbols, read from the environment (not from MarketDataProperties, whose rebinding after
     * a Nacos change may run after this listener). Invalid entries are logged and left out.
     */
    Set<Symbol> subscriptions() {
        List<String> configured = Binder.get(environment)
                .bind(MarketDataProperties.PREFIX + ".subscriptions", Bindable.listOf(String.class))
                .orElse(List.of());
        Set<Symbol> symbols = new LinkedHashSet<>();
        for (String value : configured) {
            try {
                symbols.add(Symbol.parse(value.strip()));
            } catch (IllegalArgumentException e) {
                log.warn("Ignoring invalid subscription '{}': {}", value, e.getMessage());
            }
        }
        return symbols;
    }
}
