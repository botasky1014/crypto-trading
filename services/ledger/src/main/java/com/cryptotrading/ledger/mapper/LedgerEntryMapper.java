package com.cryptotrading.ledger.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.cryptotrading.ledger.model.entity.LedgerEntry;
import java.math.BigDecimal;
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
}
