package com.cryptotrading.ledger.projection.model.dto;

/**
 * {@code POST /api/admin/portfolio/rebuild}.
 *
 * @param events balance changes replayed from ledger_entry
 * @param positions positions written
 * @param millis duration
 */
public record RebuildResult(long events, long positions, long millis) {}
