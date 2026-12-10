package com.cryptotrading.order.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.cryptotrading.order.model.entity.Order;
import com.cryptotrading.order.statemachine.OrderStatus;
import com.cryptotrading.order.statemachine.TransitionGuard;
import java.math.BigDecimal;
import java.time.Instant;
import java.util.Collection;
import java.util.List;
import java.util.Map;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Options;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;
import org.apache.ibatis.annotations.Update;
import org.jspecify.annotations.Nullable;

@Mapper
public interface OrderMapper extends BaseMapper<Order> {

    /** The next order id; the order is then inserted with it and client_order_id = "ct-" + id. */
    @Select("SELECT nextval(pg_get_serial_sequence('orders', 'id'))")
    @Options(flushCache = Options.FlushCachePolicy.TRUE, useCache = false)
    long nextId();

    /**
     * R08: the lowest limit price of the platform's open sell orders on the symbol (any user), or null. Open = not
     * final and past NEW: the order may be resting at Alpaca or about to be.
     */
    @Select("""
            SELECT min(limit_price) FROM orders
            WHERE symbol = #{symbol} AND side = 'SELL' AND type = 'LIMIT'
              AND status_rank BETWEEN 1 AND 6
            """)
    @Nullable
    BigDecimal lowestOpenSell(@Param("symbol") String symbol);

    /** R08: the highest limit price of the platform's open buy orders on the symbol (any user), or null. */
    @Select("""
            SELECT max(limit_price) FROM orders
            WHERE symbol = #{symbol} AND side = 'BUY' AND type = 'LIMIT'
              AND status_rank BETWEEN 1 AND 6
            """)
    @Nullable
    BigDecimal highestOpenBuy(@Param("symbol") String symbol);

    /**
     * Moves the order from {@code from} to {@code to} when it is still at {@code version} and the guard holds
     * (TransitionGuard): FORWARD needs {@code status_rank < toRank}; EXACT_STATUS needs {@code status = from};
     * FILL_PROGRESS needs {@code status = from} and a cumulative fill larger than the stored one. {@code
     * filled_qty} only grows. Null optional values leave their columns unchanged.
     *
     * @return 1 when the order changed, 0 when it was changed by someone else or is already further
     */
    @Update("""
            <script>
            UPDATE orders
            SET status = #{to}, version = version + 1, updated_at = #{updatedAt}, updated_by = #{updatedBy}
            <if test="filledQty != null">, filled_qty = GREATEST(filled_qty, #{filledQty})</if>
            <if test="avgFillPrice != null">, avg_fill_price = #{avgFillPrice}</if>
            <if test="alpacaOrderId != null">, alpaca_order_id = #{alpacaOrderId}</if>
            <if test="rejectReason != null">, reject_reason = #{rejectReason}</if>
            WHERE id = #{id} AND version = #{version}
            <choose>
              <when test="guard.name() == 'FORWARD'">AND status_rank &lt; #{toRank}</when>
              <when test="guard.name() == 'EXACT_STATUS'">AND status = #{from}</when>
              <otherwise>AND status = #{from} AND filled_qty &lt; #{filledQty}</otherwise>
            </choose>
            </script>
            """)
    int transition(
            @Param("id") long id,
            @Param("version") long version,
            @Param("from") OrderStatus from,
            @Param("to") OrderStatus to,
            @Param("toRank") int toRank,
            @Param("guard") TransitionGuard guard,
            @Param("filledQty") @Nullable BigDecimal filledQty,
            @Param("avgFillPrice") @Nullable BigDecimal avgFillPrice,
            @Param("alpacaOrderId") @Nullable String alpacaOrderId,
            @Param("rejectReason") @Nullable String rejectReason,
            @Param("updatedAt") Instant updatedAt,
            @Param("updatedBy") String updatedBy);

    /** The W3C traceparent stored with the order (P8-T02); null when unknown or not stored. */
    @Select("SELECT trace_parent FROM orders WHERE id = #{id}")
    @Nullable
    String selectTraceParent(@Param("id") long id);

    /** The order, locked until the end of the transaction (trade updates, P5-T06); null when unknown. */
    @Select("SELECT * FROM orders WHERE id = #{id} FOR UPDATE")
    @Options(flushCache = Options.FlushCachePolicy.TRUE, useCache = false)
    @Nullable
    Order selectForUpdate(@Param("id") long id);

    /**
     * Raises the cumulative fill without a status change (a fill reported in a status whose transition table has no
     * fill edge, e.g. CANCEL_REQUESTED, or a cancel reported before a fill): only when larger than the stored one.
     *
     * @return 1 when raised, 0 when the stored fill is not smaller
     */
    @Update("""
            <script>
            UPDATE orders
            SET filled_qty = #{filledQty}, version = version + 1, updated_at = #{updatedAt}, updated_by = #{updatedBy}
            <if test="avgFillPrice != null">, avg_fill_price = #{avgFillPrice}</if>
            WHERE id = #{id} AND filled_qty &lt; #{filledQty}
            </script>
            """)
    int raiseFilledQty(
            @Param("id") long id,
            @Param("filledQty") BigDecimal filledQty,
            @Param("avgFillPrice") @Nullable BigDecimal avgFillPrice,
            @Param("updatedAt") Instant updatedAt,
            @Param("updatedBy") String updatedBy);

    /**
     * Orders in one of {@code statuses} not changed since {@code before} with an id above {@code afterId}, by id: the
     * recovery jobs' work (P5-T07), read in pages so every order gets its turn.
     */
    @Select("""
            <script>
            SELECT * FROM orders
            WHERE status IN <foreach collection="statuses" item="s" open="(" separator="," close=")">#{s}</foreach>
              AND updated_at &lt; #{before}
              AND id &gt; #{afterId}
            ORDER BY id
            LIMIT #{limit}
            </script>
            """)
    @Options(flushCache = Options.FlushCachePolicy.TRUE, useCache = false)
    List<Order> selectUnchangedSince(
            @Param("statuses") Collection<OrderStatus> statuses,
            @Param("before") Instant before,
            @Param("afterId") long afterId,
            @Param("limit") int limit);

    /** Number of orders in the status (e.g. {@code order_unknown_current}). */
    @Select("SELECT count(*) FROM orders WHERE status = #{status}")
    @Options(flushCache = Options.FlushCachePolicy.TRUE, useCache = false)
    long countByStatus(@Param("status") OrderStatus status);

    /**
     * Every label set of the per-order metrics seen so far: one {@link Order} per distinct symbol, side, type and
     * source (only those four fields are set).
     */
    @Select("SELECT DISTINCT symbol, side, type, source FROM orders")
    @Options(flushCache = Options.FlushCachePolicy.TRUE, useCache = false)
    List<Order> selectMetricLabels();

    /** Orders per status, statuses without orders left out ({@code order_status_current}, P5-T11). */
    @Select("SELECT status, count(*) AS orders FROM orders GROUP BY status")
    @Options(flushCache = Options.FlushCachePolicy.TRUE, useCache = false)
    List<Map<String, Object>> countGroupByStatus();
}
