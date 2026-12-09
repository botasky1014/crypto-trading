package com.cryptotrading.ledger.projection.mapper;

import com.cryptotrading.ledger.projection.model.entity.Position;
import java.util.List;
import org.apache.ibatis.annotations.Insert;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;
import org.apache.ibatis.annotations.Update;
import org.jspecify.annotations.Nullable;

/** Table {@code position} of the portfolio read model. */
@Mapper
public interface PositionMapper {

    /**
     * Locks the row (or, without a row, waits for a running rebuild, which holds the table): the listener and the
     * rebuild never apply events at the same time.
     */
    @Select("""
            SELECT user_id, asset, qty, cost, avg_cost, balance_version, updated_at FROM position
            WHERE user_id = #{userId} AND asset = #{asset} FOR UPDATE
            """)
    @Nullable
    Position selectForUpdate(@Param("userId") String userId, @Param("asset") String asset);

    @Insert("""
            INSERT INTO position (user_id, asset, qty, cost, avg_cost, balance_version, updated_at)
            VALUES (#{userId}, #{asset}, #{qty}, #{cost}, #{avgCost}, #{balanceVersion}, #{updatedAt})
            ON CONFLICT (user_id, asset) DO UPDATE SET
                qty = EXCLUDED.qty, cost = EXCLUDED.cost, avg_cost = EXCLUDED.avg_cost,
                balance_version = EXCLUDED.balance_version, updated_at = EXCLUDED.updated_at
            """)
    int upsert(Position position);

    /** The user's holdings (quantity above 0), by asset. */
    @Select("""
            SELECT user_id, asset, qty, cost, avg_cost, balance_version, updated_at FROM position
            WHERE user_id = #{userId} AND qty > 0 ORDER BY asset
            """)
    List<Position> selectHoldings(@Param("userId") String userId);

    /** Every user with a holding: the hourly equity snapshot values them. */
    @Select("SELECT DISTINCT user_id FROM position WHERE qty > 0 ORDER BY user_id")
    List<String> selectUsersWithHoldings();

    /** Empties the read model before a rebuild; the lock is held until the rebuild commits. */
    @Update("TRUNCATE position, position_pending_leg, pnl_daily, portfolio_account")
    void truncate();
}
