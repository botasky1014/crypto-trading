package com.cryptotrading.ledger.model.dto;

import java.math.BigDecimal;
import org.jspecify.annotations.Nullable;

/** Row of {@code AccountBalanceMapper.assetTotals}: per asset, PLATFORM's balance and the users' sum. */
public class AssetTotals {

    private @Nullable String asset;
    private @Nullable BigDecimal platformAvailable;
    private @Nullable BigDecimal platformFrozen;
    private @Nullable BigDecimal allocated;
    private long users;

    public @Nullable String getAsset() {
        return asset;
    }

    public void setAsset(@Nullable String asset) {
        this.asset = asset;
    }

    public @Nullable BigDecimal getPlatformAvailable() {
        return platformAvailable;
    }

    public void setPlatformAvailable(@Nullable BigDecimal platformAvailable) {
        this.platformAvailable = platformAvailable;
    }

    public @Nullable BigDecimal getPlatformFrozen() {
        return platformFrozen;
    }

    public void setPlatformFrozen(@Nullable BigDecimal platformFrozen) {
        this.platformFrozen = platformFrozen;
    }

    public @Nullable BigDecimal getAllocated() {
        return allocated;
    }

    public void setAllocated(@Nullable BigDecimal allocated) {
        this.allocated = allocated;
    }

    public long getUsers() {
        return users;
    }

    public void setUsers(long users) {
        this.users = users;
    }
}
