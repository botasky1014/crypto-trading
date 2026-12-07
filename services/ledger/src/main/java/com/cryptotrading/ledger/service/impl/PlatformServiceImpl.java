package com.cryptotrading.ledger.service.impl;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.cryptotrading.ledger.client.AlpacaAccountClient;
import com.cryptotrading.ledger.mapper.AccountBalanceMapper;
import com.cryptotrading.ledger.mapper.LedgerEntryMapper;
import com.cryptotrading.ledger.model.Accounts;
import com.cryptotrading.ledger.model.dto.AlpacaHoldings;
import com.cryptotrading.ledger.model.dto.PlatformInitResult;
import com.cryptotrading.ledger.model.entity.AccountBalance;
import com.cryptotrading.ledger.model.entity.LedgerEntry;
import com.cryptotrading.ledger.model.enums.AccountType;
import com.cryptotrading.ledger.model.enums.EntryType;
import com.cryptotrading.ledger.service.PlatformService;
import java.math.BigDecimal;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * PLATFORM initialization (P4-T02): one posting {@link EntryType#BALANCE_INIT} per run, with two entries per asset
 * (PLATFORM AVAILABLE +qty, EXTERNAL -qty), and PLATFORM's balance rows, in one transaction. Alpaca is read before
 * the transaction, so no database transaction waits for the network.
 */
@Service
public class PlatformServiceImpl implements PlatformService {

    private static final Logger log = LoggerFactory.getLogger(PlatformServiceImpl.class);

    static final String REF_TYPE = "ALPACA_ACCOUNT";

    private final AlpacaAccountClient alpaca;
    private final AccountBalanceMapper balances;
    private final LedgerEntryMapper entries;
    private final TransactionTemplate transaction;

    public PlatformServiceImpl(
            AlpacaAccountClient alpaca,
            AccountBalanceMapper balances,
            LedgerEntryMapper entries,
            PlatformTransactionManager transactionManager) {
        this.alpaca = alpaca;
        this.balances = balances;
        this.entries = entries;
        this.transaction = new TransactionTemplate(transactionManager);
    }

    @Override
    public PlatformInitResult initializeFromAlpaca() {
        if (platformExists()) {
            return PlatformInitResult.alreadyInitialized();
        }
        AlpacaHoldings holdings = alpaca.holdings();
        holdings.balances().forEach((asset, qty) -> {
            if (qty.signum() < 0) {
                throw new IllegalStateException("Alpaca reports a negative " + asset + " balance: " + qty);
            }
        });
        // Checked again inside the transaction: the primary key (user_id, asset) also refuses a second run.
        return Objects.requireNonNull(transaction.execute(status -> {
            if (platformExists()) {
                return PlatformInitResult.alreadyInitialized();
            }
            return write(holdings);
        }));
    }

    // AUDIT: BALANCE_INIT
    private PlatformInitResult write(AlpacaHoldings holdings) {
        UUID txId = UUID.randomUUID();
        for (Map.Entry<String, BigDecimal> holding : holdings.balances().entrySet()) {
            String asset = holding.getKey();
            BigDecimal qty = holding.getValue();
            AccountBalance balance = new AccountBalance();
            balance.setUserId(Accounts.PLATFORM_USER_ID);
            balance.setAsset(asset);
            balance.setAvailable(qty);
            balance.setFrozen(BigDecimal.ZERO);
            balances.insert(balance);
            if (qty.signum() != 0) {
                entries.insert(entry(txId, asset, AccountType.AVAILABLE, qty, holdings.accountId()));
                entries.insert(entry(txId, asset, AccountType.EXTERNAL, qty.negate(), holdings.accountId()));
            }
        }
        log.info(
                "PLATFORM initialized from Alpaca account {} (tx {}): {}",
                holdings.accountId(),
                txId,
                holdings.balances());
        return new PlatformInitResult(true, txId, holdings.balances());
    }

    private static LedgerEntry entry(UUID txId, String asset, AccountType accountType, BigDecimal amount, String ref) {
        LedgerEntry entry = new LedgerEntry();
        entry.setTxId(txId);
        entry.setUserId(Accounts.PLATFORM_USER_ID);
        entry.setAsset(asset);
        entry.setAccountType(accountType);
        entry.setAmount(amount);
        entry.setEntryType(EntryType.BALANCE_INIT);
        entry.setRefType(REF_TYPE);
        entry.setRefId(ref);
        return entry;
    }

    private boolean platformExists() {
        return balances.exists(
                new LambdaQueryWrapper<AccountBalance>().eq(AccountBalance::getUserId, Accounts.PLATFORM_USER_ID));
    }
}
