package com.cryptotrading.ledger.service;

import com.cryptotrading.api.ledger.BalanceResponse;
import com.cryptotrading.common.web.paging.PageResponse;
import com.cryptotrading.ledger.model.dto.LedgerEntryView;
import java.util.List;
import org.jspecify.annotations.Nullable;

/** A user's own balances and entries (design.md 7.1); the caller passes the user id from the token. */
public interface BalanceQueryService {

    /** Every balance of the user, by asset; empty when the account was never opened. */
    List<BalanceResponse> balances(String userId);

    /**
     * The user's AVAILABLE and FROZEN entries, newest first (EXTERNAL counter-legs are not shown, decided
     * 2026-12-07).
     *
     * @param asset only this asset, all when {@code null}
     * @param page 1-based
     */
    PageResponse<LedgerEntryView> entries(String userId, @Nullable String asset, int page, int size);
}
