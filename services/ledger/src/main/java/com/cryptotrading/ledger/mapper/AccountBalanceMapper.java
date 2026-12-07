package com.cryptotrading.ledger.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.cryptotrading.ledger.model.dto.AssetTotals;
import com.cryptotrading.ledger.model.entity.AccountBalance;
import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;
import org.apache.ibatis.annotations.Insert;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Options;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;
import org.jspecify.annotations.Nullable;

@Mapper
public interface AccountBalanceMapper extends BaseMapper<AccountBalance> {

    /** Creates a zero balance row unless it exists (concurrency safe; the entity gets the audit columns filled). */
    @Insert("INSERT INTO account_balance (user_id, asset, available, frozen, created_at, created_by, updated_at,"
            + " updated_by, version) VALUES (#{userId}, #{asset}, 0, 0, #{createdAt}, #{createdBy}, #{updatedAt},"
            + " #{updatedBy}, #{version}) ON CONFLICT DO NOTHING")
    int insertIfAbsent(AccountBalance balance);

    /**
     * Adds the deltas when neither balance would go negative (invariant 2), in one statement under the row lock,
     * so concurrent postings never lose an update.
     *
     * @return the row after the change; {@code null} when the row does not exist or a balance would go negative
     */
    @Select("""
            UPDATE account_balance
            SET available = available + #{availableDelta}, frozen = frozen + #{frozenDelta},
                version = version + 1, updated_at = #{updatedAt}, updated_by = #{updatedBy}
            WHERE user_id = #{userId} AND asset = #{asset}
              AND available + #{availableDelta} >= 0 AND frozen + #{frozenDelta} >= 0
            RETURNING user_id, asset, available, frozen, version, created_at, created_by, updated_at, updated_by
            """)
    // A statement, not a query: never served from MyBatis' session cache.
    @Options(flushCache = Options.FlushCachePolicy.TRUE, useCache = false)
    @Nullable
    AccountBalance applyDelta(
            @Param("userId") String userId,
            @Param("asset") String asset,
            @Param("availableDelta") BigDecimal availableDelta,
            @Param("frozenDelta") BigDecimal frozenDelta,
            @Param("updatedAt") Instant updatedAt,
            @Param("updatedBy") String updatedBy);

    /**
     * The balances of the given accounts, locked for the rest of the transaction in (user_id, asset) order with
     * byte-wise collation: the order in which postings lock rows (Java string order), so the two never deadlock.
     */
    @Select("""
            <script>
            SELECT * FROM account_balance
            WHERE user_id IN <foreach collection='userIds' item='id' open='(' separator=',' close=')'>#{id}</foreach>
            ORDER BY user_id COLLATE "C", asset COLLATE "C"
            FOR UPDATE
            </script>
            """)
    @Options(flushCache = Options.FlushCachePolicy.TRUE, useCache = false)
    List<AccountBalance> selectForUpdate(@Param("userIds") List<String> userIds);

    /**
     * Per asset (every asset any account holds a row of): PLATFORM's available and frozen balance, the users' sum of
     * available + frozen, and how many users hold a positive amount. Ordered by asset.
     */
    @Select("""
            SELECT asset,
                   coalesce(sum(available) FILTER (WHERE user_id = '0'), 0)::NUMERIC(38, 18) AS platform_available,
                   coalesce(sum(frozen) FILTER (WHERE user_id = '0'), 0)::NUMERIC(38, 18) AS platform_frozen,
                   coalesce(sum(available + frozen) FILTER (WHERE user_id <> '0'), 0)::NUMERIC(38, 18) AS allocated,
                   count(*) FILTER (WHERE user_id <> '0' AND available + frozen > 0) AS users
            FROM account_balance
            GROUP BY asset
            ORDER BY asset
            """)
    List<AssetTotals> assetTotals();
}
