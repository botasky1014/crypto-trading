package com.cryptotrading.strategy.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.cryptotrading.strategy.model.entity.StrategyDef;
import org.apache.ibatis.annotations.Mapper;

/** {@code strategy_def}: read only (the rows come from Flyway). */
@Mapper
public interface StrategyDefMapper extends BaseMapper<StrategyDef> {}
