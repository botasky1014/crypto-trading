package com.cryptotrading.order.mapper;

import java.util.List;
import org.apache.ibatis.annotations.Insert;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Options;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;
import org.apache.ibatis.annotations.Update;
import org.jspecify.annotations.Nullable;

/**
 * Table {@code submit_outbox}: orders waiting to be submitted to Alpaca (written in P5-T03, delivered by the submit
 * dispatcher of P5-T04). Times are PostgreSQL's ({@code now()}), the same clock for every instance.
 */
@Mapper
public interface SubmitOutboxMapper {

    @Insert("INSERT INTO submit_outbox (order_id) VALUES (#{orderId})")
    int insert(@Param("orderId") long orderId);

    /**
     * Claims up to {@code limit} due messages for this instance: rows another instance is claiming are skipped
     * ({@code SKIP LOCKED}), and the claimed ones are not due again before the lease ends, so a message is handled
     * by one instance at a time. A message whose instance died becomes due again when its lease ends.
     *
     * @return the order ids, oldest due first
     */
    @Select("""
            UPDATE submit_outbox s
               SET next_attempt_at = now() + #{leaseMillis} * interval '1 millisecond'
              FROM (SELECT order_id
                      FROM submit_outbox
                     WHERE status = 'PENDING' AND next_attempt_at <= now()
                     ORDER BY next_attempt_at, order_id
                     LIMIT #{limit}
                       FOR UPDATE SKIP LOCKED) due
             WHERE s.order_id = due.order_id
            RETURNING s.order_id
            """)
    @Options(flushCache = Options.FlushCachePolicy.TRUE, useCache = false)
    List<Long> claimDue(@Param("limit") int limit, @Param("leaseMillis") long leaseMillis);

    /** Due again after {@code delayMillis} (e.g. no Alpaca token yet); the message stays PENDING. */
    @Update("""
            UPDATE submit_outbox
               SET next_attempt_at = now() + #{delayMillis} * interval '1 millisecond', last_error = #{reason}
             WHERE order_id = #{orderId} AND status = 'PENDING'
            """)
    int postpone(
            @Param("orderId") long orderId, @Param("delayMillis") long delayMillis, @Param("reason") String reason);

    /** One more submission to Alpaca. */
    @Update("UPDATE submit_outbox SET attempts = attempts + 1 WHERE order_id = #{orderId}")
    int countAttempt(@Param("orderId") long orderId);

    /** Done: the order was submitted (whatever the outcome) or no longer needs it; {@code note} explains the latter. */
    @Update("""
            UPDATE submit_outbox SET status = 'SENT', sent_at = now(), last_error = #{note}
             WHERE order_id = #{orderId} AND status = 'PENDING'
            """)
    int markSent(@Param("orderId") long orderId, @Param("note") @Nullable String note);
}
