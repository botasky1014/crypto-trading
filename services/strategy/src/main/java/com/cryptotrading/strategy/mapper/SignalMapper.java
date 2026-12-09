package com.cryptotrading.strategy.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.cryptotrading.strategy.model.entity.Signal;
import java.time.Instant;
import java.util.Collection;
import java.util.List;
import org.apache.ibatis.annotations.Insert;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;
import org.apache.ibatis.annotations.Update;
import org.jspecify.annotations.Nullable;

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

    /**
     * Signals with an order that may still be open, of instances that are paused or deleted (P7-T08): their orders
     * are canceled. Oldest first.
     */
    @Select("""
            SELECT s.* FROM signal s JOIN strategy_instance i ON i.id = s.instance_id
            WHERE i.status IN ('PAUSED', 'DELETED')
              AND s.order_id IS NOT NULL
              AND s.order_status NOT IN ('FILLED', 'CANCELED', 'EXPIRED', 'REJECTED', 'REJECTED_LOCAL', 'SKIPPED',
                                         'INVALID')
            ORDER BY s.triggered_at
            LIMIT #{limit}
            """)
    List<Signal> selectOpenOfInactive(@Param("limit") int limit);

    /** The order statuses of the given signals (those without one are left out). */
    @Select("""
            <script>
            SELECT * FROM signal WHERE order_status IS NOT NULL AND id IN
            <foreach item="id" collection="ids" open="(" separator="," close=")">#{id}</foreach>
            </script>
            """)
    List<Signal> selectWithStatus(@Param("ids") Collection<String> ids);

    /**
     * The order placed for the signal and its status (P7-T09), or why none was placed (SKIPPED, INVALID). A final
     * status is never replaced (a late placement response after the order already finished).
     */
    @Update("""
            UPDATE signal
            SET order_id = COALESCE(#{orderId}, order_id), order_status = #{status},
                updated_at = #{at}, updated_by = #{actor}, version = version + 1
            WHERE id = #{id}
              AND (order_status IS NULL
                   OR order_status NOT IN ('FILLED', 'CANCELED', 'EXPIRED', 'REJECTED', 'REJECTED_LOCAL', 'SKIPPED',
                                           'INVALID'))
            """)
    int recordOrder(
            @Param("id") String id,
            @Param("orderId") @Nullable Long orderId,
            @Param("status") String status,
            @Param("at") Instant at,
            @Param("actor") String actor);
}
