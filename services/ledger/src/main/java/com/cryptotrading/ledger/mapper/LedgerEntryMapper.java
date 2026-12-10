package com.cryptotrading.ledger.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.cryptotrading.ledger.model.dto.DayAssetFee;
import com.cryptotrading.ledger.model.entity.LedgerEntry;
import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;

@Mapper
public interface LedgerEntryMapper extends BaseMapper<LedgerEntry> {

    /**
     * The base asset quantity booked for the order's fills so far: the TRADE entries' EXTERNAL legs of the base asset
     * (buy −qty, sell +qty, design.md 5.4.4), as a positive amount.
     */
    @Select("""
            SELECT coalesce(abs(sum(amount)), 0) FROM ledger_entry
            WHERE ref_type = 'ORDER' AND ref_id = #{orderId} AND entry_type = 'TRADE'
              AND user_id = #{userId} AND asset = #{baseAsset} AND account_type = 'EXTERNAL'
            """)
    BigDecimal settledQty(
            @Param("orderId") String orderId, @Param("userId") String userId, @Param("baseAsset") String baseAsset);

    /**
     * Per UTC day and asset, PLATFORM's FEE account (design.md 5.4.5): the FEE entries booked in [{@code from},
     * {@code to}) by the day they were booked, plus the FEE_ADJUST entries of the daily fee adjustment by the day they
     * corrected ({@code ref_type = 'FEE_DAY'}, {@code ref_id} the ISO date, from {@code fromDay} to {@code toDay}
     * exclusive). Positive amounts are fees the platform kept.
     */
    @Select("""
            SELECT day, asset, sum(amount) AS fee FROM (
                SELECT (created_at AT TIME ZONE 'UTC')::date AS day, asset, amount FROM ledger_entry
                WHERE user_id = '0' AND account_type = 'FEE' AND entry_type = 'FEE'
                  AND created_at >= #{from} AND created_at < #{to}
                UNION ALL
                SELECT ref_id::date AS day, asset, amount FROM ledger_entry
                WHERE user_id = '0' AND account_type = 'FEE' AND entry_type = 'FEE_ADJUST'
                  AND ref_type = 'FEE_DAY' AND ref_id >= #{fromDay} AND ref_id < #{toDay}
            ) fees
            GROUP BY day, asset
            ORDER BY day, asset
            """)
    List<DayAssetFee> platformFees(
            @Param("from") Instant from,
            @Param("to") Instant to,
            @Param("fromDay") String fromDay,
            @Param("toDay") String toDay);
}
