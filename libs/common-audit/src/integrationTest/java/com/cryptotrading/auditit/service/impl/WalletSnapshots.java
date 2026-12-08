package com.cryptotrading.auditit.service.impl;

import com.cryptotrading.common.audit.AuditSnapshotProvider;
import org.jspecify.annotations.Nullable;
import org.springframework.dao.EmptyResultDataAccessException;
import org.springframework.stereotype.Component;

/** Wallet snapshots, read in the business transaction. */
@Component
class WalletSnapshots implements AuditSnapshotProvider {

    private final WalletServiceImpl wallets;

    WalletSnapshots(WalletServiceImpl wallets) {
        this.wallets = wallets;
    }

    @Override
    public String resourceType() {
        return "WALLET";
    }

    @Override
    public @Nullable Object snapshot(String resourceId) {
        try {
            return wallets.find(Long.parseLong(resourceId));
        } catch (EmptyResultDataAccessException e) {
            return null;
        }
    }
}
