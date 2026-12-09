package com.cryptotrading.ledger.projection.mapper;

import java.math.BigDecimal;
import java.time.Instant;
import java.time.LocalDate;
import org.apache.ibatis.annotations.Insert;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;

/** Table {@code pnl_daily}: realized profit per user and UTC day. */
@Mapper
public interface PnlDailyMapper {

    @Insert("""
            INSERT INTO pnl_daily (user_id, day, realized_pnl, updated_at) VALUES (#{userId}, #{day}, #{amount}, #{now})
            ON CONFLICT (user_id, day) DO UPDATE SET
                realized_pnl = pnl_daily.realized_pnl + EXCLUDED.realized_pnl, updated_at = EXCLUDED.updated_at
            """)
    int add(
            @Param("userId") String userId,
            @Param("day") LocalDate day,
            @Param("amount") BigDecimal amount,
            @Param("now") Instant now);

    /** Realized profit of the day, 0 without a row. */
    @Select("SELECT coalesce(sum(realized_pnl), 0) FROM pnl_daily WHERE user_id = #{userId} AND day = #{day}")
    BigDecimal sumDay(@Param("userId") String userId, @Param("day") LocalDate day);

    /** Realized profit of all days. */
    @Select("SELECT coalesce(sum(realized_pnl), 0) FROM pnl_daily WHERE user_id = #{userId}")
    BigDecimal sumAll(@Param("userId") String userId);
}
