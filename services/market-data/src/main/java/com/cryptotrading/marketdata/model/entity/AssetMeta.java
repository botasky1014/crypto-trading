package com.cryptotrading.marketdata.model.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import com.cryptotrading.common.mybatis.entity.BaseEntity;
import com.cryptotrading.marketdata.model.enums.AssetStatus;
import java.math.BigDecimal;
import lombok.Getter;
import lombok.Setter;
import org.jspecify.annotations.Nullable;

/**
 * Table {@code asset_meta}: precision rules of one trading pair (design.md 2.1), synced from Alpaca.
 * Fields are nullable only because MyBatis creates the object before filling it.
 */
@Getter
@Setter
@TableName("asset_meta")
public class AssetMeta extends BaseEntity {

    /** Alpaca format, e.g. {@code BTC/USD}. */
    @TableId(type = IdType.INPUT)
    private @Nullable String symbol;

    private @Nullable AssetStatus status;

    /** Smallest order quantity in the base asset. */
    private @Nullable BigDecimal minOrderSize;

    /** Quantity step. */
    private @Nullable BigDecimal qtyIncrement;

    /** Price step. */
    private @Nullable BigDecimal priceIncrement;

    /** Smallest buy order amount in USD. */
    private @Nullable BigDecimal minOrderNotional;
}
