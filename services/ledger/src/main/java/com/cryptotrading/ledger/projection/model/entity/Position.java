package com.cryptotrading.ledger.projection.model.entity;

import java.math.BigDecimal;
import java.time.Instant;
import lombok.Getter;
import lombok.Setter;
import org.jspecify.annotations.Nullable;

/**
 * Row of {@code position} (read model, no audit columns). Fields are nullable only because MyBatis creates the object
 * before filling it.
 */
@Getter
@Setter
public class Position {

    private @Nullable String userId;
    private @Nullable String asset;
    /** Available + frozen. */
    private @Nullable BigDecimal qty;
    /** USD paid for {@code qty}. */
    private @Nullable BigDecimal cost;

    private @Nullable BigDecimal avgCost;
    /** balanceVersion of the last applied event. */
    private long balanceVersion;

    private @Nullable Instant updatedAt;
}
