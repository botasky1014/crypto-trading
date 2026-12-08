package com.cryptotrading.audit.service.impl;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.extension.plugins.pagination.Page;
import com.cryptotrading.audit.converter.AuditLogConverter;
import com.cryptotrading.audit.mapper.AuditLogMapper;
import com.cryptotrading.audit.model.dto.AuditLogFilter;
import com.cryptotrading.audit.model.dto.AuditLogView;
import com.cryptotrading.audit.model.entity.AuditLogEntry;
import com.cryptotrading.audit.service.AuditQueryService;
import com.cryptotrading.common.audit.Audited;
import com.cryptotrading.common.web.paging.PageResponse;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/** Audit queries on {@code audit_log}, newest {@code occurred_at} first. */
@Service
public class AuditQueryServiceImpl implements AuditQueryService {

    private final AuditLogMapper logs;

    public AuditQueryServiceImpl(AuditLogMapper logs) {
        this.logs = logs;
    }

    /** The query itself is recorded ({@code AUDIT_QUERY}, resource {@code AUDIT_LOG:<filters>}, design.md 5.9.5). */
    @Override
    @Transactional
    @Audited(action = "AUDIT_QUERY", resourceType = "AUDIT_LOG", resourceId = "#filter.describe()")
    public PageResponse<AuditLogView> search(AuditLogFilter filter, int page, int size) {
        LambdaQueryWrapper<AuditLogEntry> query = new LambdaQueryWrapper<AuditLogEntry>()
                .eq(filter.actorId() != null, AuditLogEntry::getActorId, filter.actorId())
                .eq(filter.action() != null, AuditLogEntry::getAction, filter.action())
                .eq(filter.resourceType() != null, AuditLogEntry::getResourceType, filter.resourceType())
                .eq(filter.resourceId() != null, AuditLogEntry::getResourceId, filter.resourceId())
                .eq(filter.result() != null, AuditLogEntry::getResult, filter.result())
                .ge(filter.from() != null, AuditLogEntry::getOccurredAt, filter.from())
                .lt(filter.to() != null, AuditLogEntry::getOccurredAt, filter.to());
        return page(query, page, size);
    }

    @Override
    @Transactional(readOnly = true)
    public PageResponse<AuditLogView> activity(String userId, int page, int size) {
        LambdaQueryWrapper<AuditLogEntry> query = new LambdaQueryWrapper<AuditLogEntry>()
                .and(mine -> mine.eq(AuditLogEntry::getActorId, userId).or().eq(AuditLogEntry::getOnBehalfOf, userId));
        return page(query, page, size);
    }

    private PageResponse<AuditLogView> page(LambdaQueryWrapper<AuditLogEntry> query, int page, int size) {
        query.orderByDesc(AuditLogEntry::getOccurredAt).orderByDesc(AuditLogEntry::getSeq);
        Page<AuditLogEntry> result = logs.selectPage(Page.of(page, size), query);
        return new PageResponse<>(
                result.getRecords().stream().map(AuditLogConverter::toView).toList(), page, size, result.getTotal());
    }
}
