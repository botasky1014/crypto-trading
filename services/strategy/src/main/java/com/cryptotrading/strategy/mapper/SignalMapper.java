package com.cryptotrading.strategy.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.cryptotrading.strategy.model.entity.Signal;
import org.apache.ibatis.annotations.Insert;
import org.apache.ibatis.annotations.Mapper;

/** {@code signal}. */
@Mapper
public interface SignalMapper extends BaseMapper<Signal> {

    /**
     * Inserts a signal unless one with its id exists (a signal decided again after a restart or takeover, or by a
     * former owner that has not stopped yet). Audit columns are filled in (entity as the only parameter).
     *
     * @return 1 when inserted, 0 when the signal existed
     */
    @Insert("""
            INSERT INTO signal (id, instance_id, user_id, symbol, action, side, order_type, qty, notional, limit_price,
                                reason, triggered_at, created_at, created_by, updated_at, updated_by, version)
            VALUES (#{id}, #{instanceId}, #{userId}, #{symbol}, #{action}, #{side}, #{orderType}, #{qty}, #{notional},
                    #{limitPrice}, #{reason}, #{triggeredAt}, #{createdAt}, #{createdBy}, #{updatedAt}, #{updatedBy}, 0)
            ON CONFLICT (id) DO NOTHING
            """)
    int insertIfAbsent(Signal signal);
}
