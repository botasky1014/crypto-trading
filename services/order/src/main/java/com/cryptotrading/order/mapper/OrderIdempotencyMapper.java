package com.cryptotrading.order.mapper;

import java.time.Instant;
import java.util.UUID;
import org.apache.ibatis.annotations.Insert;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;
import org.jspecify.annotations.Nullable;

/** Table {@code order_idempotency} (design.md 5.3.3). */
@Mapper
public interface OrderIdempotencyMapper {

    /**
     * Records the key for the order unless the user used it before (concurrency safe: a concurrent insert of the
     * same key waits for the other transaction and then inserts nothing).
     *
     * @return 1 when recorded, 0 when the key exists
     */
    @Insert("""
            INSERT INTO order_idempotency (user_id, idempotency_key, order_id, created_at, created_by, updated_at,
                updated_by, version)
            VALUES (#{userId}, #{key}, #{orderId}, #{now}, #{actor}, #{now}, #{actor}, 0)
            ON CONFLICT DO NOTHING
            """)
    int insertIfAbsent(
            @Param("userId") String userId,
            @Param("key") UUID key,
            @Param("orderId") long orderId,
            @Param("now") Instant now,
            @Param("actor") String actor);

    /** The order of an earlier request with this key, or null. */
    @Select("SELECT order_id FROM order_idempotency WHERE user_id = #{userId} AND idempotency_key = #{key}")
    @Nullable
    Long findOrderId(@Param("userId") String userId, @Param("key") UUID key);
}
