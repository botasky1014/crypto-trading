package com.cryptotrading.ledger.model.dto;

import com.cryptotrading.api.ledger.BalanceResponse;
import java.util.List;

/** Audit snapshot of resource type {@code BALANCE} (P6-T04): every balance row of one account, by asset. */
public record BalanceSnapshot(String userId, List<BalanceResponse> balances) {}
