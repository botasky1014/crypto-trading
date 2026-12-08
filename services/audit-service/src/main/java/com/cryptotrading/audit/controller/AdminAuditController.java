package com.cryptotrading.audit.controller;

import com.cryptotrading.audit.model.dto.AuditLogFilter;
import com.cryptotrading.audit.model.dto.AuditLogView;
import com.cryptotrading.audit.model.dto.ChainCheckResult;
import com.cryptotrading.audit.service.AuditQueryService;
import com.cryptotrading.audit.service.ChainCheckService;
import com.cryptotrading.common.web.paging.PageResponse;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;
import java.time.Instant;
import java.util.List;
import org.jspecify.annotations.Nullable;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/** Admin audit search and chain check (role admin: common-web rule for /api/admin/**). */
@RestController
public class AdminAuditController {

    private final AuditQueryService queries;
    private final ChainCheckService chainCheck;

    public AdminAuditController(AuditQueryService queries, ChainCheckService chainCheck) {
        this.queries = queries;
        this.chainCheck = chainCheck;
    }

    /**
     * Audit records, newest first, filtered by actor, action, resource, result and time ({@code from} inclusive,
     * {@code to} exclusive, ISO-8601). The search is recorded as {@code AUDIT_QUERY}.
     */
    @GetMapping("/api/admin/audit-logs")
    public PageResponse<AuditLogView> search(
            @RequestParam(required = false) @Nullable @Size(max = 128) String actorId,
            @RequestParam(required = false) @Nullable @Pattern(regexp = "[A-Z][A-Z0-9_]{0,63}") String action,
            @RequestParam(required = false) @Nullable @Pattern(regexp = "[A-Z][A-Z0-9_]{0,63}") String resourceType,
            @RequestParam(required = false) @Nullable @Size(max = 512) String resourceId,
            @RequestParam(required = false) @Nullable @Pattern(regexp = "SUCCESS|FAILURE|DENIED") String result,
            @RequestParam(required = false) @Nullable Instant from,
            @RequestParam(required = false) @Nullable Instant to,
            @RequestParam(defaultValue = "1") @Min(1) int page,
            @RequestParam(defaultValue = "" + PageResponse.DEFAULT_SIZE) @Min(1) @Max(PageResponse.MAX_SIZE) int size) {
        AuditLogFilter filter = new AuditLogFilter(
                blankToNull(actorId),
                blankToNull(action),
                blankToNull(resourceType),
                blankToNull(resourceId),
                blankToNull(result),
                from,
                to);
        return queries.search(filter, page, size);
    }

    /** Checks every hash chain now (the daily job does the same); the result per partition. */
    @PostMapping("/api/admin/audit-chain/check")
    public List<ChainCheckResult> checkChains() {
        return chainCheck.checkAll();
    }

    private static @Nullable String blankToNull(@Nullable String value) {
        return value == null || value.isBlank() ? null : value;
    }
}
