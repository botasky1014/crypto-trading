package com.cryptotrading.strategy.model.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import com.cryptotrading.common.mybatis.entity.BaseEntity;
import com.cryptotrading.strategy.model.enums.StrategyType;
import lombok.Getter;
import lombok.Setter;
import org.jspecify.annotations.Nullable;

/** Table {@code strategy_def}: a built-in strategy type and the JSON Schema of its parameters (Flyway V1). */
@Getter
@Setter
@TableName("strategy_def")
public class StrategyDef extends BaseEntity {

    @TableId(type = IdType.INPUT)
    private @Nullable StrategyType type;

    /** JSON Schema (draft 2020-12) of the parameters. */
    private @Nullable String paramsSchema;
}
