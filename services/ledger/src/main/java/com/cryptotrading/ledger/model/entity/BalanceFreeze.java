package com.cryptotrading.ledger.model.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import com.cryptotrading.common.mybatis.entity.BaseEntity;
import com.cryptotrading.ledger.model.enums.FreezeStatus;
import java.math.BigDecimal;
import lombok.Getter;
import lombok.Setter;
import org.jspecify.annotations.Nullable;

/**
 * The freeze of one order (table {@code balance_freeze}, design.md's {@code freeze}): amount = consumed (by
 * trades) + released (unfrozen) + what is still frozen.
 */
@Getter
@Setter
@TableName("balance_freeze")
public class BalanceFreeze extends BaseEntity {

    @TableId(type = IdType.AUTO)
    private @Nullable Long id;

    private @Nullable String userId;
    private @Nullable Long orderId;
    private @Nullable String asset;
    private @Nullable BigDecimal amount;
    private @Nullable BigDecimal consumed;
    private @Nullable BigDecimal released;
    private @Nullable FreezeStatus status;

    /** amount − consumed − released. */
    public BigDecimal remaining() {
        return required(amount).subtract(required(consumed)).subtract(required(released));
    }

    private static BigDecimal required(@Nullable BigDecimal value) {
        if (value == null) {
            throw new IllegalStateException("Freeze amounts are not loaded");
        }
        return value;
    }
}
