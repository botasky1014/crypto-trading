package com.cryptotrading.ledger.service.impl;

import com.cryptotrading.common.core.money.Decimals;
import com.cryptotrading.common.kafka.idempotency.ConsumedEvents;
import com.cryptotrading.ledger.config.LedgerProperties;
import com.cryptotrading.ledger.mapper.BalanceFreezeMapper;
import com.cryptotrading.ledger.model.dto.OrderUpdate;
import com.cryptotrading.ledger.model.dto.TradeSettlement;
import com.cryptotrading.ledger.model.enums.TradeSide;
import com.cryptotrading.ledger.service.LedgerService;
import com.cryptotrading.ledger.service.OrderSettlementService;
import java.math.BigDecimal;
import java.util.Objects;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * Fills and final states of orders (design.md 5.4.4, 5.4.5; P5-T05). Buy: the quote asset leaves the freeze, the base
 * asset arrives, the fee is taken from the base asset; sell: the other way round. Amounts are this fill's, not the
 * cumulative ones; the order's events arrive in order (key = userId).
 */
@Service
class OrderSettlementServiceImpl implements OrderSettlementService {

    static final String CONSUMER = "ledger-order-events";

    private static final Logger log = LoggerFactory.getLogger(OrderSettlementServiceImpl.class);

    private final ConsumedEvents consumedEvents;
    private final LedgerService ledger;
    private final BalanceFreezeMapper freezes;
    private final LedgerProperties properties;

    OrderSettlementServiceImpl(
            ConsumedEvents consumedEvents,
            LedgerService ledger,
            BalanceFreezeMapper freezes,
            LedgerProperties properties) {
        this.consumedEvents = consumedEvents;
        this.ledger = ledger;
        this.freezes = freezes;
        this.properties = properties;
    }

    @Override
    @Transactional
    public boolean apply(OrderUpdate update) {
        if (!consumedEvents.markConsumed(CONSUMER, update.eventId())) {
            return false;
        }
        if (OrderUpdate.FILLED_EVENT.equals(update.eventType())) {
            settle(update);
        }
        if (update.isFinal()) {
            release(update);
        }
        return true;
    }

    private void settle(OrderUpdate update) {
        BigDecimal qty = Objects.requireNonNull(update.fillQty(), "fillQty of an OrderFilled event");
        BigDecimal price = Objects.requireNonNull(update.fillPrice(), "fillPrice of an OrderFilled event");
        int slash = update.symbol().indexOf('/');
        if (slash <= 0) {
            throw new IllegalArgumentException("Symbol without quote asset: " + update.symbol());
        }
        String base = update.symbol().substring(0, slash);
        String quote = update.symbol().substring(slash + 1);
        ledger.settleTrade(
                new TradeSettlement(update.orderId(), update.userId(), update.side(), base, quote, qty, price));

        // The fee is taken from what the user received, as Alpaca does (docs/verification/alpaca-findings.md).
        boolean buy = update.side() == TradeSide.BUY;
        BigDecimal received = buy ? qty : Decimals.roundDown(qty.multiply(price), Decimals.STORAGE_SCALE);
        BigDecimal fee =
                Decimals.roundDown(received.multiply(properties.getFee().getEstimatedRate()), Decimals.STORAGE_SCALE);
        if (fee.signum() > 0) {
            ledger.chargeFee(update.orderId(), update.userId(), buy ? base : quote, fee);
        }
    }

    /** UNFREEZE of the remainder; an order without a freeze (never frozen) has nothing to release. */
    private void release(OrderUpdate update) {
        if (freezes.selectByOrderIdForUpdate(update.orderId()) == null) {
            log.warn("Order {} is {} but has no freeze; nothing to release", update.orderId(), update.status());
            return;
        }
        ledger.unfreeze(update.orderId());
    }
}
