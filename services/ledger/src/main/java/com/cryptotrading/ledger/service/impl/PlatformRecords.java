package com.cryptotrading.ledger.service.impl;

import com.cryptotrading.common.audit.Audited;
import com.cryptotrading.ledger.mapper.AccountBalanceMapper;
import com.cryptotrading.ledger.model.Accounts;
import com.cryptotrading.ledger.model.dto.AlpacaHoldings;
import com.cryptotrading.ledger.model.dto.PlatformInitResult;
import com.cryptotrading.ledger.model.dto.Posting;
import com.cryptotrading.ledger.model.dto.PostingLeg;
import com.cryptotrading.ledger.model.entity.AccountBalance;
import com.cryptotrading.ledger.model.enums.AccountType;
import com.cryptotrading.ledger.model.enums.EntryType;
import com.cryptotrading.ledger.service.PostingService;
import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/** PLATFORM initialization's transactional, audited step (BALANCE_INIT, P6-T04), see {@link PlatformServiceImpl}. */
@Service
public class PlatformRecords {

    private static final Logger log = LoggerFactory.getLogger(PlatformRecords.class);

    private final AccountBalanceMapper balances;
    private final PostingService postings;

    public PlatformRecords(AccountBalanceMapper balances, PostingService postings) {
        this.balances = balances;
        this.postings = postings;
    }

    /** Checked again inside the transaction: the primary key (user_id, asset) also refuses a second run. */
    @Transactional
    @Audited(
            action = "BALANCE_INIT",
            resourceType = LedgerSnapshots.BALANCE,
            resourceId = "'" + Accounts.PLATFORM_USER_ID + "'",
            reason = "'Alpaca account ' + #holdings.accountId()",
            failedWhen = "!#result.initialized()",
            errorCode = "'ALREADY_INITIALIZED'")
    public PlatformInitResult initialize(AlpacaHoldings holdings) {
        if (PlatformServiceImpl.platformExists(balances)) {
            return PlatformInitResult.alreadyInitialized();
        }
        return write(holdings);
    }

    private PlatformInitResult write(AlpacaHoldings holdings) {
        List<PostingLeg> legs = new ArrayList<>();
        for (Map.Entry<String, BigDecimal> holding : holdings.balances().entrySet()) {
            String asset = holding.getKey();
            BigDecimal qty = holding.getValue();
            // Every asset gets its row, even at 0: PLATFORM counts as initialized from now on.
            AccountBalance balance = new AccountBalance();
            balance.setUserId(Accounts.PLATFORM_USER_ID);
            balance.setAsset(asset);
            balances.insertIfAbsent(balance);
            if (qty.signum() != 0) {
                legs.add(new PostingLeg(Accounts.PLATFORM_USER_ID, asset, AccountType.AVAILABLE, qty));
                legs.add(new PostingLeg(Accounts.PLATFORM_USER_ID, asset, AccountType.EXTERNAL, qty.negate()));
            }
        }
        UUID txId = null;
        if (!legs.isEmpty()) {
            txId = postings.post(new Posting(
                            EntryType.BALANCE_INIT, PlatformServiceImpl.REF_TYPE, holdings.accountId(), legs))
                    .txId();
        }
        log.info(
                "PLATFORM initialized from Alpaca account {} (tx {}): {}",
                holdings.accountId(),
                txId,
                holdings.balances());
        return new PlatformInitResult(true, txId, holdings.balances());
    }
}
