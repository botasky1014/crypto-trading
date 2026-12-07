package com.cryptotrading.ledger.model.dto;

import com.cryptotrading.ledger.model.enums.AccountType;
import com.cryptotrading.ledger.model.enums.EntryType;
import java.math.BigDecimal;
import java.time.Instant;
import java.util.UUID;
import org.jspecify.annotations.Nullable;

/**
 * One change of the user's available or frozen balance ({@code GET /api/ledger/entries}).
 *
 * @param amount positive when the balance grew, negative when it shrank
 * @param txId the posting the entry belongs to (entries of one posting share it)
 * @param refType what caused the posting, e.g. PROVISION, ADMIN, ORDER
 */
public record LedgerEntryView(
        long id,
        UUID txId,
        String asset,
        AccountType accountType,
        BigDecimal amount,
        EntryType entryType,
        @Nullable String refType,
        @Nullable String refId,
        Instant createdAt) {}
