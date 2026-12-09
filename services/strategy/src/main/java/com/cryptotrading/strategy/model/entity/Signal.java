package com.cryptotrading.strategy.model.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import com.cryptotrading.common.mybatis.entity.BaseEntity;
import java.math.BigDecimal;
import java.time.Instant;
import lombok.Getter;
import lombok.Setter;
import org.jspecify.annotations.Nullable;

/**
 * Table {@code signal}: a trading decision of an instance (design.md 5.7.2). Written by the strategies (P7-T06 to
 * P7-T08); the order executor (P7-T09) fills in the order.
 */
@Getter
@Setter
@TableName("signal")
public class Signal extends BaseEntity {

    /** Deterministic: instance ID + trigger time + action; the order's Idempotency-Key. */
    @TableId(type = IdType.INPUT)
    private @Nullable String id;

    private @Nullable Long instanceId;

    private @Nullable String userId;

    private @Nullable String symbol;

    private @Nullable String action;

    private @Nullable String side;

    private @Nullable String orderType;

    private @Nullable BigDecimal qty;

    private @Nullable BigDecimal notional;

    private @Nullable BigDecimal limitPrice;

    private @Nullable String reason;

    private @Nullable Instant triggeredAt;

    private @Nullable Long orderId;

    private @Nullable String orderStatus;
}
