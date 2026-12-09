package com.cryptotrading.ledger.service.impl;

import com.cryptotrading.common.core.money.Decimals;
import com.cryptotrading.common.kafka.idempotency.ConsumedEvents;
import com.cryptotrading.ledger.config.LedgerProperties;
import com.cryptotrading.ledger.mapper.BalanceFreezeMapper;
import com.cryptotrading.ledger.mapper.LedgerEntryMapper;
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
 * cumulative ones.
 *
 * <p>Trade updates can arrive out of order (a {@code fill} before the {@code partial_fill}), so a final event may
 * report a cumulative fill the ledger has not booked yet: the rest of the freeze is released only once the booked
 * quantity reaches the event's {@code filledQty} (decided 2026-12-08, P5-T06). The late fill's event carries the
 * order's final status and releases it then.
 */
@Service
class OrderSettlementServiceImpl implements OrderSettlementService {

    static final String CONSUMER = "ledger-order-events";

    private static final Logger log = LoggerFactory.getLogger(OrderSettlementServiceImpl.class);

    private final ConsumedEvents consumedEvents;
    private final LedgerService ledger;
    private final BalanceFreezeMapper freezes;
    private final LedgerEntryMapper entries;
    private final LedgerProperties properties;

    OrderSettlementServiceImpl(
            ConsumedEvents consumedEvents,
            LedgerService ledger,
            BalanceFreezeMapper freezes,
            LedgerEntryMapper entries,
            LedgerProperties properties) {
        this.consumedEvents = consumedEvents;
        this.ledger = ledger;
        this.freezes = freezes;
        this.entries = entries;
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
        String base = baseAsset(update);
        String quote = update.symbol().substring(base.length() + 1);
        ledger.settleTrade(
                new TradeSettlement(update.orderId(), update.userId(), update.side(), base, quote, qty, price));
        log.info(
                "Order {}: settled {} {} {} at {}",
                update.orderId(),
                update.side(),
                qty.stripTrailingZeros().toPlainString(),
                base,
                price.stripTrailingZeros().toPlainString());

        // The fee is taken from what the user received and, per fill, rounded up to the asset's unit, as Alpaca does
        // (docs/verification/alpaca-findings.md, P5-T12), so the user never holds more than the account does. It is
        // never more than the fill itself.
        boolean buy = update.side() == TradeSide.BUY;
        String feeAsset = buy ? base : quote;
        BigDecimal received = buy ? qty : Decimals.roundDown(qty.multiply(price), Decimals.STORAGE_SCALE);
        LedgerProperties.Fee settings = properties.getFee();
        BigDecimal fee = Decimals.roundUp(received.multiply(settings.getEstimatedRate()), settings.unitOf(feeAsset))
                .min(received);
        if (fee.signum() > 0) {
            ledger.chargeFee(update.orderId(), update.userId(), feeAsset, fee);
        }
    }

    /**
     * UNFREEZE of the remainder once every fill is booked; an order without a freeze (never frozen) has nothing to
     * release.
     */
    private void release(OrderUpdate update) {
        if (freezes.selectByOrderIdForUpdate(update.orderId()) == null) {
            log.warn("Order {} is {} but has no freeze; nothing to release", update.orderId(), update.status());
            return;
        }
        BigDecimal settled = entries.settledQty(Long.toString(update.orderId()), update.userId(), baseAsset(update));
        if (settled.compareTo(update.filledQty()) < 0) {
            log.info(
                    "Order {} is {} with {} filled but {} booked; releasing after the missing fills",
                    update.orderId(),
                    update.status(),
                    update.filledQty().stripTrailingZeros().toPlainString(),
                    settled.stripTrailingZeros().toPlainString());
            return;
        }
        ledger.unfreeze(update.orderId());
        log.info("Order {} is {}: remaining freeze released", update.orderId(), update.status());
    }

    /** BTC of BTC/USD. */
    private static String baseAsset(OrderUpdate update) {
        int slash = update.symbol().indexOf('/');
        if (slash <= 0) {
            throw new IllegalArgumentException("Symbol without quote asset: " + update.symbol());
        }
        return update.symbol().substring(0, slash);
    }
}
