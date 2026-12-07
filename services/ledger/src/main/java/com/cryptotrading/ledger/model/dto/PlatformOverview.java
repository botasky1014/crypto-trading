package com.cryptotrading.ledger.model.dto;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;
import org.jspecify.annotations.Nullable;

/**
 * The platform's funds ({@code GET /api/admin/platform}, design.md 5.4).
 *
 * @param assets per asset: PLATFORM's balance and what the users hold
 * @param provisionAmount USD every new account gets
 * @param openingsLeft how many more accounts PLATFORM's available USD can open
 * @param reconcile state of the platform reconciliation
 */
public record PlatformOverview(
        List<PlatformAsset> assets, BigDecimal provisionAmount, long openingsLeft, Reconcile reconcile) {

    public PlatformOverview {
        assets = List.copyOf(assets);
    }

    /**
     * One asset of the platform.
     *
     * @param platformAvailable PLATFORM's available balance
     * @param platformFrozen PLATFORM's frozen balance
     * @param allocated what all users hold: Σ(available + frozen) of every account but PLATFORM (decided 2026-12-07)
     * @param users number of user accounts holding some of the asset
     */
    public record PlatformAsset(
            String asset, BigDecimal platformAvailable, BigDecimal platformFrozen, BigDecimal allocated, long users) {}

    /**
     * State of the platform reconciliation.
     *
     * @param lastRunAt when the last reconciliation run finished; {@code null} before the first run
     * @param lastResult its result: OK, DIFF or FAILED; {@code null} before the first run
     * @param openDiffs differences waiting for an admin (reconcile_diff OPEN)
     */
    public record Reconcile(
            @Nullable Instant lastRunAt, @Nullable String lastResult, long openDiffs) {}
}
