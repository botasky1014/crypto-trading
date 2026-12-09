package com.cryptotrading.ledger.projection.model.entity;

import java.math.BigDecimal;
import java.time.Instant;
import lombok.Getter;
import lombok.Setter;
import org.jspecify.annotations.Nullable;

/** Row of {@code equity_snapshot}. */
@Getter
@Setter
public class EquityPoint {

    private @Nullable String userId;
    private @Nullable Instant takenAt;
    private @Nullable BigDecimal equity;
}
