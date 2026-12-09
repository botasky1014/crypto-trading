package com.cryptotrading.ledger.projection.model.entity;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.UUID;
import lombok.Getter;
import lombok.Setter;
import org.jspecify.annotations.Nullable;

/**
 * One balance change rebuilt from {@code ledger_entry} ({@code ProjectionReplayMapper}): what the BalanceChanged
 * event of that change carried.
 */
@Getter
@Setter
public class ReplayRow {

    private @Nullable UUID txId;
    private @Nullable String userId;
    private @Nullable String asset;
    private @Nullable String entryType;
    private @Nullable String refType;
    private @Nullable String refId;
    private @Nullable BigDecimal qtyDelta;
    private @Nullable BigDecimal qtyAfter;
    private long balanceVersion;
    private @Nullable Instant occurredAt;
}
