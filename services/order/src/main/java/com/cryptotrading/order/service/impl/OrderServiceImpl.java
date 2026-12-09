package com.cryptotrading.order.service.impl;

import com.cryptotrading.common.core.error.BusinessException;
import com.cryptotrading.common.core.money.Decimals;
import com.cryptotrading.common.observability.logging.LogFields;
import com.cryptotrading.order.client.LedgerClient;
import com.cryptotrading.order.client.RiskClient;
import com.cryptotrading.order.converter.OrderConverter;
import com.cryptotrading.order.exception.OrderErrorCode;
import com.cryptotrading.order.mapper.OrderIdempotencyMapper;
import com.cryptotrading.order.mapper.OrderMapper;
import com.cryptotrading.order.model.dto.FreezeAmount;
import com.cryptotrading.order.model.dto.FreezeResult;
import com.cryptotrading.order.model.dto.OrderResponse;
import com.cryptotrading.order.model.dto.PlaceOrderRequest;
import com.cryptotrading.order.model.dto.RiskVerdict;
import com.cryptotrading.order.model.entity.Order;
import com.cryptotrading.order.model.enums.OrderSide;
import com.cryptotrading.order.model.enums.OrderSource;
import com.cryptotrading.order.model.enums.OrderType;
import com.cryptotrading.order.model.enums.RejectReason;
import com.cryptotrading.order.service.OrderService;
import com.cryptotrading.order.service.UserTradingGuard;
import com.cryptotrading.order.statemachine.OrderStatus;
import java.math.BigDecimal;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;
import org.jspecify.annotations.Nullable;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.dao.DataAccessException;
import org.springframework.stereotype.Service;

/**
 * The first half of the order Saga (design.md 5.3.2, P5-T03). Local steps are short transactions (OrderRecords);
 * risk and ledger are called between them, never inside a transaction:
 *
 * <ol>
 *   <li>idempotency: a known key returns the first order; otherwise the order is stored NEW with the key;
 *   <li>trading guard (account reset, P6) and R08 (crossing the platform's own open limit orders);
 *   <li>risk over gRPC; a rejection or no answer ends in REJECTED_LOCAL with nothing frozen;
 *   <li>ledger freeze; a refusal ends in REJECTED_LOCAL; an unknown outcome is released before rejecting;
 *   <li>FUNDS_FROZEN + submit_outbox in one transaction; if that fails the freeze is released.
 * </ol>
 */
@Service
class OrderServiceImpl implements OrderService {

    private static final Logger log = LoggerFactory.getLogger(OrderServiceImpl.class);

    private final OrderRecords records;
    private final OrderMapper orders;
    private final OrderIdempotencyMapper idempotency;
    private final UserTradingGuard tradingGuard;
    private final RiskClient risk;
    private final LedgerClient ledger;
    private final FreezeCalculator freezeCalculator;
    private final MarketPrices prices;
    private final OrderMetrics metrics;

    OrderServiceImpl(
            OrderRecords records,
            OrderMapper orders,
            OrderIdempotencyMapper idempotency,
            UserTradingGuard tradingGuard,
            RiskClient risk,
            LedgerClient ledger,
            FreezeCalculator freezeCalculator,
            MarketPrices prices,
            OrderMetrics metrics) {
        this.records = records;
        this.orders = orders;
        this.idempotency = idempotency;
        this.tradingGuard = tradingGuard;
        this.risk = risk;
        this.ledger = ledger;
        this.freezeCalculator = freezeCalculator;
        this.prices = prices;
        this.metrics = metrics;
    }

    @Override
    public OrderResponse place(String userId, UUID idempotencyKey, PlaceOrderRequest request, OrderSource source) {
        validate(request);
        Long known = idempotency.findOrderId(userId, idempotencyKey);
        if (known != null) {
            return current(known);
        }
        Order order = newOrder(userId, request, source);
        if (!records.insertNew(order, idempotencyKey)) {
            // A concurrent request with the same key was first.
            return current(Objects.requireNonNull(idempotency.findOrderId(userId, idempotencyKey)));
        }
        metrics.orderPlaced(order);
        LogFields.withOrderId(Objects.requireNonNull(order.getId()), () -> {
            process(order);
            log.info(
                    "Order {} placed: {} {} {} ({}) -> {}",
                    order.getId(),
                    order.getSide(),
                    order.getType(),
                    order.getSymbol(),
                    order.getSource(),
                    order.getStatus());
        });
        return OrderConverter.toResponse(order);
    }

    private void process(Order order) {
        String userId = Objects.requireNonNull(order.getUserId());
        long orderId = Objects.requireNonNull(order.getId());
        Optional<String> blocked = tradingGuard.blockReason(userId, Objects.requireNonNull(order.getSource()));
        if (blocked.isPresent()) {
            reject(order, blocked.get());
            return;
        }
        if (crossesOpenOrders(order)) {
            reject(order, RejectReason.R08.name());
            return;
        }
        RiskVerdict verdict = risk.check(order);
        switch (verdict.outcome()) {
            case REJECTED -> {
                reject(order, verdict.rule() == null || verdict.rule().isBlank() ? "RISK_REJECTED" : verdict.rule());
                return;
            }
            case UNAVAILABLE -> {
                reject(order, RejectReason.RISK_UNAVAILABLE.name());
                return;
            }
            case PASSED -> {}
        }
        Optional<FreezeAmount> amount = freezeCalculator.amount(order, () -> buyReference(order));
        if (amount.isEmpty()) {
            reject(order, RejectReason.NO_REFERENCE_PRICE.name());
            return;
        }
        FreezeResult frozen = ledger.freeze(orderId, userId, amount.get());
        switch (frozen.outcome()) {
            case REFUSED -> reject(order, Objects.requireNonNull(frozen.code()));
            case UNKNOWN -> {
                if (ledger.release(orderId)) {
                    reject(order, RejectReason.LEDGER_UNAVAILABLE.name());
                } else {
                    // Left NEW: the recovery of stuck NEW orders (P5-T07) releases and rejects it later.
                    log.error("Order {} stays NEW: the freeze outcome is unknown and could not be released", orderId);
                }
            }
            case FROZEN -> markFrozen(order);
        }
    }

    private void markFrozen(Order order) {
        long orderId = Objects.requireNonNull(order.getId());
        boolean marked;
        try {
            marked = records.markFrozen(order);
        } catch (RuntimeException e) {
            log.error("Order {} could not be marked FUNDS_FROZEN, releasing the freeze", orderId, e);
            marked = false;
        }
        if (!marked && !ledger.release(orderId)) {
            log.error("Order {}: the freeze of an order that is not FUNDS_FROZEN could not be released", orderId);
        }
    }

    private void reject(Order order, String reason) {
        if (records.rejectNew(order, reason)) {
            metrics.orderRejected(reason);
        } else {
            log.warn("Order {} was no longer NEW when rejecting it with {}", order.getId(), reason);
        }
    }

    /** R08 (design.md 5.5): a limit order must not cross the platform's open opposite limit orders. */
    private boolean crossesOpenOrders(Order order) {
        BigDecimal limit = order.getLimitPrice();
        if (order.getType() != OrderType.LIMIT || limit == null) {
            return false;
        }
        String symbol = Objects.requireNonNull(order.getSymbol());
        if (order.getSide() == OrderSide.BUY) {
            BigDecimal lowestSell = orders.lowestOpenSell(symbol);
            return lowestSell != null && Decimals.ge(limit, lowestSell);
        }
        BigDecimal highestBuy = orders.highestOpenBuy(symbol);
        return highestBuy != null && Decimals.le(limit, highestBuy);
    }

    private Optional<BigDecimal> buyReference(Order order) {
        try {
            return prices.buyReference(Objects.requireNonNull(order.getSymbol()));
        } catch (DataAccessException e) {
            log.warn("No reference price for order {}: {}", order.getId(), e.getMessage());
            return Optional.empty();
        }
    }

    private OrderResponse current(long orderId) {
        return OrderConverter.toResponse(Objects.requireNonNull(orders.selectById(orderId), "order " + orderId));
    }

    private Order newOrder(String userId, PlaceOrderRequest request, OrderSource source) {
        long id = orders.nextId();
        Order order = new Order();
        order.setId(id);
        order.setClientOrderId(Order.clientOrderId(id));
        order.setUserId(userId);
        order.setSymbol(request.symbol().strip());
        order.setSource(source);
        order.setType(request.type());
        order.setSide(request.side());
        order.setTif(request.tif());
        order.setQty(request.qty());
        order.setNotional(request.notional());
        order.setLimitPrice(request.limitPrice());
        order.setStatus(OrderStatus.NEW);
        order.setFilledQty(BigDecimal.ZERO);
        return order;
    }

    /** Only market and limit orders as in design.md 5.4.3: notional only for a market buy, sells by quantity. */
    static void validate(PlaceOrderRequest request) {
        @Nullable BigDecimal qty = request.qty();
        @Nullable BigDecimal notional = request.notional();
        if ((qty == null) == (notional == null)) {
            throw invalid("Exactly one of qty and notional is required");
        }
        if (notional != null && (request.type() != OrderType.MARKET || request.side() != OrderSide.BUY)) {
            throw invalid("notional is only allowed for a market buy");
        }
        if (request.type() == OrderType.LIMIT && request.limitPrice() == null) {
            throw invalid("limitPrice is required for a limit order");
        }
        if (request.type() == OrderType.MARKET && request.limitPrice() != null) {
            throw invalid("limitPrice is not allowed for a market order");
        }
        for (@Nullable BigDecimal value : new BigDecimal[] {qty, notional, request.limitPrice()}) {
            if (value != null && value.stripTrailingZeros().scale() > Decimals.STORAGE_SCALE) {
                throw invalid("At most " + Decimals.STORAGE_SCALE + " decimal places");
            }
        }
    }

    private static BusinessException invalid(String detail) {
        return new BusinessException(OrderErrorCode.INVALID_ORDER, detail);
    }
}
