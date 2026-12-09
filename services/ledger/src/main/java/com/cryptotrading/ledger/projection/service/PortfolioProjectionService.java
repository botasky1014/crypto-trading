package com.cryptotrading.ledger.projection.service;

import com.cryptotrading.ledger.projection.model.ProjectionEvent;
import com.cryptotrading.ledger.projection.model.dto.RebuildResult;
import java.time.Instant;

/**
 * Keeps the portfolio read model (design.md 5.4.7) from the balance changes of ledger.events. Depends only on the
 * events' content, never on the ledger's write model (ArchUnit, {@code ArchitectureTest}).
 */
public interface PortfolioProjectionService {

    /**
     * Applies one balance change. Idempotent: a change whose balance version was already applied is skipped (repeated
     * or late deliveries). The first leg of a TRADE posting waits for the other one.
     */
    void apply(ProjectionEvent event);

    /**
     * Empties positions and realized profit and replays every balance change from ledger_entry (equity snapshots are
     * kept: they need the prices of their hour). Events consumed meanwhile wait for it and are then skipped or applied
     * by version.
     */
    RebuildResult rebuild();

    /** Drops TRADE legs that waited longer than until {@code before}; returns how many. */
    int dropPendingLegs(Instant before);
}
