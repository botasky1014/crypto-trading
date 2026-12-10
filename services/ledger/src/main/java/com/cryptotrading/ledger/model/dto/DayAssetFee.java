package com.cryptotrading.ledger.model.dto;

import java.math.BigDecimal;
import java.time.LocalDate;
import org.jspecify.annotations.Nullable;

/** Row of {@code LedgerEntryMapper.platformFees}: the PLATFORM FEE account's net fee of one UTC day and asset. */
public class DayAssetFee {

    private @Nullable LocalDate day;
    private @Nullable String asset;
    private @Nullable BigDecimal fee;

    public @Nullable LocalDate getDay() {
        return day;
    }

    public void setDay(@Nullable LocalDate day) {
        this.day = day;
    }

    public @Nullable String getAsset() {
        return asset;
    }

    public void setAsset(@Nullable String asset) {
        this.asset = asset;
    }

    public @Nullable BigDecimal getFee() {
        return fee;
    }

    public void setFee(@Nullable BigDecimal fee) {
        this.fee = fee;
    }
}
