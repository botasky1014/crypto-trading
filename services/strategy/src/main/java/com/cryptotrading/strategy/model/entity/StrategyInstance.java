package com.cryptotrading.strategy.model.entity;

import com.baomidou.mybatisplus.annotation.FieldStrategy;
import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableField;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import com.cryptotrading.common.mybatis.entity.BaseEntity;
import com.cryptotrading.strategy.model.enums.StrategyStatus;
import com.cryptotrading.strategy.model.enums.StrategyType;
import java.time.Instant;
import lombok.Getter;
import lombok.Setter;
import org.jspecify.annotations.Nullable;

/** Table {@code strategy_instance}: one strategy of a user on one pair (design.md 5.7.2). */
@Getter
@Setter
@TableName("strategy_instance")
public class StrategyInstance extends BaseEntity {

    @TableId(type = IdType.AUTO)
    private @Nullable Long id;

    /** Keycloak sub of the owner. */
    private @Nullable String userId;

    private @Nullable StrategyType type;

    /** Pair, e.g. {@code BTC/USD}. */
    private @Nullable String symbol;

    /** JSON object valid against the type's schema. */
    private @Nullable String params;

    private StrategyStatus status = StrategyStatus.PAUSED;

    /** When a time-driven strategy (DCA) runs next (P7-T07). */
    @TableField(updateStrategy = FieldStrategy.ALWAYS)
    private @Nullable Instant nextRunAt;

    private @Nullable Instant startedAt;

    private @Nullable Instant pausedAt;

    private @Nullable Instant deletedAt;
}
