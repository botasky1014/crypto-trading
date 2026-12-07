package com.cryptotrading.ledger.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.cryptotrading.ledger.model.entity.BalanceFreeze;
import org.apache.ibatis.annotations.Insert;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Options;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;
import org.jspecify.annotations.Nullable;

@Mapper
public interface BalanceFreezeMapper extends BaseMapper<BalanceFreeze> {

    /**
     * Creates the order's freeze unless it has one (a concurrent duplicate waits for the first transaction).
     *
     * @return 1 when created, 0 when the order already had a freeze
     */
    @Insert("INSERT INTO balance_freeze (user_id, order_id, asset, amount, consumed, released, status, created_at,"
            + " created_by, updated_at, updated_by, version) VALUES (#{userId}, #{orderId}, #{asset}, #{amount}, 0, 0,"
            + " 'ACTIVE', #{createdAt}, #{createdBy}, #{updatedAt}, #{updatedBy}, #{version})"
            + " ON CONFLICT (order_id) DO NOTHING")
    int insertIfAbsent(BalanceFreeze freeze);

    /** The order's freeze, locked for the rest of the transaction. */
    @Select("SELECT * FROM balance_freeze WHERE order_id = #{orderId} FOR UPDATE")
    @Options(flushCache = Options.FlushCachePolicy.TRUE, useCache = false)
    @Nullable
    BalanceFreeze selectByOrderIdForUpdate(@Param("orderId") long orderId);
}
