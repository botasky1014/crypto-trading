package com.cryptotrading.order.model.entity;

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
 * One execution of an order as reported by Alpaca's trade updates (table {@code order_fill}, P5-T06): this
 * execution's quantity and price, stored once per Alpaca execution id.
 */
@Getter
@Setter
@TableName("order_fill")
public class OrderFill extends BaseEntity {

    @TableId(type = IdType.AUTO)
    private @Nullable Long id;

    private @Nullable Long orderId;

    private @Nullable String executionId;

    private @Nullable BigDecimal qty;

    private @Nullable BigDecimal price;

    private @Nullable Instant filledAt;
}
