package com.cryptotrading.audit.service;

import com.cryptotrading.audit.model.dto.AuditLogFilter;
import com.cryptotrading.audit.model.dto.AuditLogView;
import com.cryptotrading.common.web.paging.PageResponse;

/** Audit queries (design.md 5.9.5), newest first. */
public interface AuditQueryService {

    /** Admin search; recorded itself as {@code AUDIT_QUERY}. */
    PageResponse<AuditLogView> search(AuditLogFilter filter, int page, int size);

    /** Records where the user acted ({@code actorId}) or was acted for ({@code onBehalfOf}). */
    PageResponse<AuditLogView> activity(String userId, int page, int size);
}
