package com.cryptotrading.audit.mapper;

import com.cryptotrading.audit.model.entity.ChainHead;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import org.apache.ibatis.annotations.Arg;
import org.apache.ibatis.annotations.ConstructorArgs;
import org.apache.ibatis.annotations.Insert;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Options;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;
import org.apache.ibatis.annotations.Update;
import org.jspecify.annotations.Nullable;

/**
 * Hash chain bookkeeping: {@code audit_chain_head}, {@code audit_chain_seq}, {@code audit_chain_anchor}, {@code
 * audit_chain_check}, and the monthly partitions of {@code audit_log}.
 */
@Mapper
public interface AuditChainMapper {

    /** Creates the head of an empty chain (64 zeros); no-op when it exists. */
    @Insert("INSERT INTO audit_chain_head (partition, last_seq, last_hash) VALUES (#{partition}, 0, repeat('0', 64))"
            + " ON CONFLICT DO NOTHING")
    int insertHeadIfAbsent(@Param("partition") int partition);

    /** The chain head, locked until the transaction ends: appends to one chain are serialized. */
    @Select("SELECT partition, last_seq, last_hash FROM audit_chain_head WHERE partition = #{partition} FOR UPDATE")
    @ConstructorArgs({
        @Arg(column = "partition", javaType = int.class),
        @Arg(column = "last_seq", javaType = long.class),
        @Arg(column = "last_hash", javaType = String.class)
    })
    @Options(flushCache = Options.FlushCachePolicy.TRUE, useCache = false)
    ChainHead lockHead(@Param("partition") int partition);

    @Update("UPDATE audit_chain_head SET last_seq = #{seq}, last_hash = #{hash} WHERE partition = #{partition}")
    int updateHead(@Param("partition") int partition, @Param("seq") long seq, @Param("hash") String hash);

    /** Fails with a unique violation when the sequence number is taken: a chain never forks. */
    @Insert("INSERT INTO audit_chain_seq (partition, seq, recorded_at) VALUES (#{partition}, #{seq}, #{recordedAt})")
    int insertSeq(@Param("partition") int partition, @Param("seq") long seq, @Param("recordedAt") Instant recordedAt);

    @Select("SELECT partition, last_seq, last_hash FROM audit_chain_head ORDER BY partition")
    @ConstructorArgs({
        @Arg(column = "partition", javaType = int.class),
        @Arg(column = "last_seq", javaType = long.class),
        @Arg(column = "last_hash", javaType = String.class)
    })
    List<ChainHead> heads();

    @Select("SELECT partition, seq, hash FROM audit_chain_anchor WHERE partition = #{partition}")
    @ConstructorArgs({
        @Arg(column = "partition", javaType = int.class),
        @Arg(column = "seq", javaType = long.class),
        @Arg(column = "hash", javaType = String.class)
    })
    @Nullable
    ChainHead anchor(@Param("partition") int partition);

    @Insert("INSERT INTO audit_chain_check (run_id, partition, ok, records_checked, last_seq, broken_seq, detail)"
            + " VALUES (#{runId}, #{partition}, #{ok}, #{recordsChecked}, #{lastSeq}, #{brokenSeq}, #{detail})")
    int insertCheck(
            @Param("runId") UUID runId,
            @Param("partition") int partition,
            @Param("ok") boolean ok,
            @Param("recordsChecked") long recordsChecked,
            @Param("lastSeq") long lastSeq,
            @Param("brokenSeq") @Nullable Long brokenSeq,
            @Param("detail") @Nullable String detail);

    /** Partitions whose latest check found the chain broken. */
    @Select("SELECT partition FROM (SELECT DISTINCT ON (partition) partition, ok FROM audit_chain_check"
            + " ORDER BY partition, id DESC) latest WHERE NOT ok")
    List<Integer> brokenPartitions();

    /** Creates the monthly partition of {@code audit_log} containing {@code at} if missing; returns its name. */
    @Select("SELECT ensure_audit_log_partition(#{at})")
    @Options(flushCache = Options.FlushCachePolicy.TRUE, useCache = false)
    String ensurePartition(@Param("at") Instant at);
}
