package com.cryptotrading.audit.controller;

import com.cryptotrading.audit.model.dto.AuditLogView;
import com.cryptotrading.audit.service.AuditQueryService;
import com.cryptotrading.common.web.paging.PageResponse;
import com.cryptotrading.common.web.security.CurrentUser;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/** The signed-in user's own operations (design.md 5.9.5). */
@RestController
public class MyActivityController {

    private final AuditQueryService queries;

    public MyActivityController(AuditQueryService queries) {
        this.queries = queries;
    }

    /** Records where the user is the actor or the one acted for, newest first. */
    @GetMapping("/api/me/activity")
    public PageResponse<AuditLogView> activity(
            @RequestParam(defaultValue = "1") @Min(1) int page,
            @RequestParam(defaultValue = "" + PageResponse.DEFAULT_SIZE) @Min(1) @Max(PageResponse.MAX_SIZE) int size) {
        return queries.activity(CurrentUser.get().id(), page, size);
    }
}
