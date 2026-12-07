package com.cryptotrading.ledger.model.dto;

import com.cryptotrading.ledger.model.enums.AccountType;
import java.math.BigDecimal;

/**
 * One entry of a posting: debit positive, credit negative. AVAILABLE and FROZEN legs change the account's balance;
 * EXTERNAL and FEE legs only record the counterpart.
 */
public record PostingLeg(String userId, String asset, AccountType accountType, BigDecimal amount) {}
