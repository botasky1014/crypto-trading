package com.cryptotrading.ledger.controller;

import com.cryptotrading.common.web.paging.PageResponse;
import com.cryptotrading.common.web.security.CurrentUser;
import com.cryptotrading.ledger.model.dto.ConfirmDiffRequest;
import com.cryptotrading.ledger.model.dto.ReconcileDiffView;
import com.cryptotrading.ledger.model.dto.ReconcileRunView;
import com.cryptotrading.ledger.model.enums.ReconcileDiffStatus;
import com.cryptotrading.ledger.model.enums.ReconcileTrigger;
import com.cryptotrading.ledger.service.ReconcileService;
import jakarta.validation.Valid;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import org.jspecify.annotations.Nullable;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/** Platform reconciliation for admins (design.md 5.4.6, 7.1); role {@code admin} (common-web, /api/admin/**). */
@RestController
public class AdminReconcileController {

    private final ReconcileService reconcile;

    public AdminReconcileController(ReconcileService reconcile) {
        this.reconcile = reconcile;
    }

    /**
     * Runs the reconciliation now and returns the run (result OK, DIFF or FAILED). 409 RECONCILE_RUNNING while
     * another run holds the lock.
     */
    @PostMapping("/api/admin/reconcile/run")
    public ReconcileRunView run() {
        return reconcile.run(ReconcileTrigger.MANUAL, CurrentUser.get().id());
    }

    /** Differences, newest first, optionally of one status. */
    @GetMapping("/api/admin/reconcile-diffs")
    public PageResponse<ReconcileDiffView> diffs(
            @RequestParam(required = false) @Nullable ReconcileDiffStatus status,
            @RequestParam(defaultValue = "1") @Min(1) int page,
            @RequestParam(defaultValue = "" + PageResponse.DEFAULT_SIZE) @Min(1) @Max(PageResponse.MAX_SIZE) int size) {
        return reconcile.diffs(status, page, size);
    }

    /**
     * Books the OPEN difference to PLATFORM (RECONCILE posting). 400 without a reason, 404 RECONCILE_DIFF_NOT_FOUND,
     * 409 RECONCILE_DIFF_NOT_OPEN or INSUFFICIENT_PLATFORM_FUNDS.
     */
    @PostMapping("/api/admin/reconcile-diffs/{id}/confirm")
    public ReconcileDiffView confirm(@PathVariable long id, @Valid @RequestBody ConfirmDiffRequest request) {
        return reconcile.confirm(id, request.reason(), CurrentUser.get().id());
    }
}
