package com.cryptotrading.ledger.model.dto;

import com.cryptotrading.ledger.model.enums.EntryType;
import java.util.List;
import org.jspecify.annotations.Nullable;

/**
 * A ledger posting: legs that sum to 0 per asset (invariant 1), written as entries with one tx_id together with the
 * balance changes.
 */
public record Posting(
        EntryType entryType,
        @Nullable String refType,
        @Nullable String refId,
        List<PostingLeg> legs) {

    public Posting {
        legs = List.copyOf(legs);
    }
}
