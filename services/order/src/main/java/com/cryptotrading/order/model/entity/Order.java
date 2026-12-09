package com.cryptotrading.order.model.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import com.cryptotrading.common.mybatis.entity.BaseEntity;
import com.cryptotrading.order.model.enums.OrderSide;
import com.cryptotrading.order.model.enums.OrderSource;
import com.cryptotrading.order.model.enums.OrderType;
import com.cryptotrading.order.model.enums.TimeInForce;
import com.cryptotrading.order.statemachine.OrderStatus;
import java.math.BigDecimal;
import java.util.UUID;
import lombok.Getter;
import lombok.Setter;
import org.jspecify.annotations.Nullable;

/**
 * An order (table {@code orders}, design.md 5.3). The status changes only through {@code OrderStatusService} (the
 * state machine and its guarded update), never through {@code updateById}. {@code status_rank} is a generated
 * column and not mapped.
 */
@Getter
@Setter
@TableName("orders")
public class Order extends BaseEntity {

    /** Prefix of the client_order_id sent to Alpaca (design.md 5.3.3). */
    public static final String CLIENT_ORDER_ID_PREFIX = "ct-";

    // Taken from the sequence before the insert (OrderMapper.nextId), so client_order_id can be written with it.
    @TableId(type = IdType.INPUT)
    private @Nullable Long id;

    private @Nullable String clientOrderId;

    private @Nullable String userId;

    private @Nullable String symbol;

    private @Nullable OrderSource source;

    private @Nullable OrderType type;

    private @Nullable OrderSide side;

    private @Nullable TimeInForce tif;

    private @Nullable BigDecimal qty;

    private @Nullable BigDecimal notional;

    private @Nullable BigDecimal limitPrice;

    private @Nullable OrderStatus status;

    private @Nullable BigDecimal filledQty;

    private @Nullable BigDecimal avgFillPrice;

    private @Nullable String alpacaOrderId;

    private @Nullable String rejectReason;

    /** Idempotency-Key of the request that created the order (P7-T06; carried by order.events). */
    private @Nullable UUID idempotencyKey;

    /** W3C traceparent of the placing request (P8-T02): later work on the order continues that trace. */
    private @Nullable String traceParent;

    public static String clientOrderId(long orderId) {
        return CLIENT_ORDER_ID_PREFIX + orderId;
    }
}
