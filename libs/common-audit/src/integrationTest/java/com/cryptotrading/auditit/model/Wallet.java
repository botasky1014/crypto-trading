package com.cryptotrading.auditit.model;

import com.cryptotrading.common.audit.AuditMasked;
import java.math.BigDecimal;

/** Snapshot of a wallet: {@code apiSecret} is left out by name, {@code note} by annotation. */
public record Wallet(
        long id,
        String owner,
        BigDecimal balance,
        String apiSecret,
        @AuditMasked String note) {}
