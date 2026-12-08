package com.cryptotrading.audit.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.cryptotrading.audit.model.entity.AuditLogEntry;
import java.util.List;
import org.apache.ibatis.annotations.Insert;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;

/** Table {@code audit_log} (append-only: INSERT and SELECT only, design.md 5.9.4). Searches use the wrapper API. */
@Mapper
public interface AuditLogMapper extends BaseMapper<AuditLogEntry> {

    @Insert("""
            INSERT INTO audit_log (partition, seq, prev_hash, hash, event_id, occurred_at, recorded_at, service, action,
                resource_type, resource_id, actor_type, actor_id, on_behalf_of, client_ip, user_agent, trace_id, result,
                error_code, before, after, reason)
            VALUES (#{partition}, #{seq}, #{prevHash}, #{hash}, #{eventId}, #{occurredAt}, #{recordedAt}, #{service},
                #{action}, #{resourceType}, #{resourceId}, #{actorType}, #{actorId}, #{onBehalfOf}, #{clientIp},
                #{userAgent}, #{traceId}, #{result}, #{errorCode}, #{before}, #{after}, #{reason})
            """)
    int append(AuditLogEntry entry);

    /** Records of one chain with {@code afterSeq < seq <= maxSeq}, in chain order, at most {@code limit}. */
    @Select("""
            SELECT * FROM audit_log
            WHERE partition = #{partition} AND seq > #{afterSeq} AND seq <= #{maxSeq}
            ORDER BY seq
            LIMIT #{limit}
            """)
    List<AuditLogEntry> chainPage(
            @Param("partition") int partition,
            @Param("afterSeq") long afterSeq,
            @Param("maxSeq") long maxSeq,
            @Param("limit") int limit);
}
