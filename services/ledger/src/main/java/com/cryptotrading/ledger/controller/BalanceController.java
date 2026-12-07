package com.cryptotrading.ledger.controller;

import com.cryptotrading.api.ledger.BalanceResponse;
import com.cryptotrading.common.web.paging.PageResponse;
import com.cryptotrading.common.web.security.CurrentUser;
import com.cryptotrading.ledger.model.dto.LedgerEntryView;
import com.cryptotrading.ledger.service.BalanceQueryService;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.Pattern;
import java.util.List;
import org.jspecify.annotations.Nullable;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/** The signed-in user's balances and entries (design.md 7.1): always the token's user, never a parameter. */
@RestController
public class BalanceController {

    private final BalanceQueryService queries;

    public BalanceController(BalanceQueryService queries) {
        this.queries = queries;
    }

    /** Available and frozen per asset; empty until the account is opened. */
    @GetMapping("/api/balances")
    public List<BalanceResponse> balances() {
        return queries.balances(CurrentUser.get().id());
    }

    /**
     * The user's balance changes, newest first. 400 VALIDATION_FAILED for page &lt; 1, size outside 1–100 or a
     * malformed asset.
     */
    @GetMapping("/api/ledger/entries")
    public PageResponse<LedgerEntryView> entries(
            @RequestParam(required = false) @Nullable @Pattern(regexp = "[A-Za-z0-9]{1,16}") String asset,
            @RequestParam(defaultValue = "1") @Min(1) int page,
            @RequestParam(defaultValue = "" + PageResponse.DEFAULT_SIZE) @Min(1) @Max(PageResponse.MAX_SIZE) int size) {
        return queries.entries(CurrentUser.get().id(), asset, page, size);
    }
}
