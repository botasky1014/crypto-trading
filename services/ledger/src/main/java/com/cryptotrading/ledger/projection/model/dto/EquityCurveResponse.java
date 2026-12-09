package com.cryptotrading.ledger.projection.model.dto;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;

/**
 * {@code GET /api/portfolio/equity}: the hourly equity snapshots of the range, oldest first, and the current equity
 * (the curve's live end, not stored).
 *
 * @param range 1d, 7d or 30d
 */
public record EquityCurveResponse(String range, List<Point> points, Point current) {

    public record Point(Instant time, BigDecimal equity) {}
}
