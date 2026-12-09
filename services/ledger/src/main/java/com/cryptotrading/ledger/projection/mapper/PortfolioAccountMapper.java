package com.cryptotrading.ledger.projection.mapper;

import java.math.BigDecimal;
import java.time.Instant;
import org.apache.ibatis.annotations.Insert;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;
import org.jspecify.annotations.Nullable;

/** Table {@code portfolio_account}: per user figures of the read model that are not per asset (initial funds). */
@Mapper
public interface PortfolioAccountMapper {

    /** The user's initial funds; null without a row. */
    @Select("SELECT initial_funds FROM portfolio_account WHERE user_id = #{userId}")
    @Nullable
    BigDecimal selectInitialFunds(@Param("userId") String userId);

    @Insert("""
            INSERT INTO portfolio_account (user_id, initial_funds, updated_at) VALUES (#{userId}, #{initialFunds}, #{now})
            ON CONFLICT (user_id) DO UPDATE SET initial_funds = EXCLUDED.initial_funds, updated_at = EXCLUDED.updated_at
            """)
    int upsert(
            @Param("userId") String userId, @Param("initialFunds") BigDecimal initialFunds, @Param("now") Instant now);
}
