package com.cryptotrading.events;

/** Kafka topics (design.md 6.2), created by scripts/kafka-topics.sh. Dead letter topics: {@code <topic>.DLT}. */
public final class Topics {

    /** {@code MarketTrade}, key = symbol. */
    public static final String MD_TRADES = "md.trades";

    /** {@code MarketQuote}, key = symbol. */
    public static final String MD_QUOTES = "md.quotes";

    /** {@code OrderBookSnapshot}, key = symbol. */
    public static final String MD_ORDERBOOK = "md.orderbook";

    /** {@code Bar} with timeframe M1, key = symbol. */
    public static final String MD_BARS_1M = "md.bars.1m";

    /** {@code Bar} with timeframes M5 / M15 / H1, key = symbol. */
    public static final String MD_BARS_AGG = "md.bars.agg";

    /** {@code BalanceChanged}, key = userId (design.md 6.2), published through the outbox (P4-T03). */
    public static final String LEDGER_EVENTS = "ledger.events";

    /** {@code OrderEvent}, key = userId (design.md 6.2), published through the outbox (P5-T04). */
    public static final String ORDER_EVENTS = "order.events";

    /**
     * {@code AuditEvent}, key = {@code resourceType:resourceId} (design.md 5.9.4), published through each service's
     * {@code audit_outbox} (P6-T02) and consumed by audit-service.
     */
    public static final String AUDIT_EVENTS = "audit.events";

    /** {@code StrategySignal}, key = strategy instance id (design.md 6.2), published through strategy's outbox (P7-T09). */
    public static final String STRATEGY_SIGNALS = "strategy.signals";

    private Topics() {}
}
