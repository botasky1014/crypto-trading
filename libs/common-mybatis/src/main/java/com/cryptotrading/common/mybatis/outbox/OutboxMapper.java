package com.cryptotrading.common.mybatis.outbox;

import java.util.List;
import org.apache.ibatis.annotations.Delete;
import org.apache.ibatis.annotations.Insert;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;
import org.apache.ibatis.annotations.Update;

/**
 * Table {@code outbox} (common-mybatis {@code db/fragments/outbox.sql}) or another table with the same structure
 * (common-audit's {@code audit_outbox}); {@code table} is a name checked by {@link OutboxStore}, inserted as text.
 * Registered by {@link OutboxStore}, not by the service's mapper scan. Times come from the database clock ({@code now()}), so instances with skewed
 * clocks agree on what is due.
 */
interface OutboxMapper {

    @Insert("INSERT INTO ${table} (topic, msg_key, payload_type, payload, headers)"
            + " VALUES (#{topic}, #{key}, #{payloadType}, #{payload}, CAST(#{headers} AS jsonb))")
    int insert(
            @Param("table") String table,
            @Param("topic") String topic,
            @Param("key") String key,
            @Param("payloadType") String payloadType,
            @Param("payload") byte[] payload,
            @Param("headers") String headers);

    /**
     * Locks up to {@code limit} due messages that are the first pending message of their topic and key, skipping
     * rows another instance holds ({@code FOR UPDATE SKIP LOCKED}). A message whose key has an earlier pending one
     * (held by another instance, or waiting for its retry) is not a head and waits. Locks last until the caller's
     * transaction ends.
     */
    @Select("""
            SELECT id, topic, msg_key, payload_type, payload, headers::text AS headers, attempts
            FROM ${table} o
            WHERE status = 'PENDING' AND next_attempt_at <= now()
              AND NOT EXISTS (
                  SELECT 1 FROM ${table} e
                  WHERE e.status = 'PENDING' AND e.topic = o.topic AND e.msg_key = o.msg_key AND e.id < o.id
              )
            ORDER BY id
            LIMIT #{limit}
            FOR UPDATE SKIP LOCKED
            """)
    List<OutboxRow> claimHeads(@Param("table") String table, @Param("limit") int limit);

    /**
     * Locks up to {@code limit} further pending messages of the keys whose heads the caller holds, in id order.
     * Nobody else can hold them (they are not heads while the caller's head is pending), so a plain {@code FOR
     * UPDATE} never waits and never leaves a gap in a key's sequence.
     */
    @Select("""
            <script>
            SELECT id, topic, msg_key, payload_type, payload, headers::text AS headers, attempts
            FROM ${table}
            WHERE status = 'PENDING'
              AND id NOT IN <foreach collection='heads' item='h' open='(' separator=',' close=')'>#{h.id}</foreach>
              AND (topic, msg_key) IN
                  <foreach collection='heads' item='h' open='(' separator=',' close=')'>(#{h.topic}, #{h.msgKey})</foreach>
            ORDER BY id
            LIMIT #{limit}
            FOR UPDATE
            </script>
            """)
    List<OutboxRow> claimFollowers(
            @Param("table") String table, @Param("heads") List<OutboxRow> heads, @Param("limit") int limit);

    @Update("""
            <script>
            UPDATE ${table} SET status = 'SENT', sent_at = now(), attempts = attempts + 1, last_error = NULL
            WHERE id IN <foreach collection='ids' item='id' open='(' separator=',' close=')'>#{id}</foreach>
            </script>
            """)
    int markSent(@Param("table") String table, @Param("ids") List<Long> ids);

    @Update("UPDATE ${table} SET attempts = attempts + 1, last_error = #{error},"
            + " next_attempt_at = now() + #{delayMillis} * interval '1 millisecond' WHERE id = #{id}")
    int markFailed(
            @Param("table") String table,
            @Param("id") long id,
            @Param("delayMillis") long delayMillis,
            @Param("error") String error);

    /** Deletes up to {@code limit} messages delivered longer than {@code retentionMillis} ago. */
    @Delete("DELETE FROM ${table} WHERE id IN (SELECT id FROM ${table} WHERE status = 'SENT'"
            + " AND sent_at < now() - #{retentionMillis} * interval '1 millisecond' LIMIT #{limit})")
    int deleteSent(
            @Param("table") String table, @Param("retentionMillis") long retentionMillis, @Param("limit") int limit);

    @Select("SELECT count(*) AS pending, count(*) FILTER (WHERE attempts >= #{stuckAttempts}) AS stuck,"
            + " CAST(EXTRACT(EPOCH FROM now() - min(created_at)) * 1000 AS bigint) AS oldest_age_millis"
            + " FROM ${table} WHERE status = 'PENDING'")
    OutboxStatsRow stats(@Param("table") String table, @Param("stuckAttempts") int stuckAttempts);

    @Select("SELECT to_regclass('${table}') IS NOT NULL")
    boolean tableExists(@Param("table") String table);
}
