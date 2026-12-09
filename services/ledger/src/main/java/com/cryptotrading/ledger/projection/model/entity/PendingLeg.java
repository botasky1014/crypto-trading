package com.cryptotrading.ledger.projection.model.entity;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.UUID;
import lombok.Getter;
import lombok.Setter;
import org.jspecify.annotations.Nullable;

/** Row of {@code position_pending_leg}: the first leg of a TRADE posting, waiting for the other one. */
@Getter
@Setter
public class PendingLeg {

    private @Nullable UUID txId;
    private @Nullable String userId;
    private @Nullable String asset;
    private @Nullable BigDecimal qtyDelta;
    private @Nullable BigDecimal qtyAfter;
    private long balanceVersion;
    private @Nullable Instant occurredAt;
}
