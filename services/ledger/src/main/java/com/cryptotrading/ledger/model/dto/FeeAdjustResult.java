package com.cryptotrading.ledger.model.dto;

import com.cryptotrading.ledger.model.FeeAdjustments.Adjustment;
import com.cryptotrading.ledger.model.FeeAdjustments.DayAsset;
import java.time.LocalDate;
import java.util.List;

/**
 * One run of the daily fee adjustment (P8-T09).
 *
 * @param first the oldest UTC day compared
 * @param last the newest UTC day compared
 * @param posted the FEE_ADJUST postings of this run
 * @param waiting asset-days with a ledger fee and no Alpaca fee yet (not adjusted)
 */
public record FeeAdjustResult(LocalDate first, LocalDate last, List<Adjustment> posted, List<DayAsset> waiting) {

    /** A run that compared nothing (the lock was taken, or {@code start-date} is after the newest day). */
    public static FeeAdjustResult none(LocalDate first, LocalDate last) {
        return new FeeAdjustResult(first, last, List.of(), List.of());
    }
}
