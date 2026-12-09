package com.cryptotrading.ledger.projection.mapper;

import com.cryptotrading.ledger.projection.model.entity.PendingLeg;
import java.time.Instant;
import java.util.UUID;
import org.apache.ibatis.annotations.Delete;
import org.apache.ibatis.annotations.Insert;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;
import org.jspecify.annotations.Nullable;

/** Table {@code position_pending_leg}: first legs of TRADE postings waiting for their other leg. */
@Mapper
public interface PendingLegMapper {

    /** Keeps the leg; a repeated delivery of the same leg changes nothing. */
    @Insert("""
            INSERT INTO position_pending_leg (tx_id, user_id, asset, qty_delta, qty_after, balance_version, occurred_at)
            VALUES (#{txId}, #{userId}, #{asset}, #{qtyDelta}, #{qtyAfter}, #{balanceVersion}, #{occurredAt})
            ON CONFLICT DO NOTHING
            """)
    int insert(PendingLeg leg);

    /** The waiting leg of the same posting and user in another asset. */
    @Select("""
            SELECT tx_id, user_id, asset, qty_delta, qty_after, balance_version, occurred_at FROM position_pending_leg
            WHERE tx_id = #{txId} AND user_id = #{userId} AND asset <> #{asset}
            LIMIT 1 FOR UPDATE
            """)
    @Nullable
    PendingLeg selectOther(@Param("txId") UUID txId, @Param("userId") String userId, @Param("asset") String asset);

    @Delete("DELETE FROM position_pending_leg WHERE tx_id = #{txId} AND user_id = #{userId} AND asset = #{asset}")
    int delete(@Param("txId") UUID txId, @Param("userId") String userId, @Param("asset") String asset);

    /** Drops legs whose other leg never came (should not happen: both are in one Kafka partition, back to back). */
    @Delete("DELETE FROM position_pending_leg WHERE occurred_at < #{before}")
    int deleteOlderThan(@Param("before") Instant before);
}
