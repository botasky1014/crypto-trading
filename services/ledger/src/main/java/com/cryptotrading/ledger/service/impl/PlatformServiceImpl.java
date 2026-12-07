package com.cryptotrading.ledger.service.impl;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.cryptotrading.ledger.client.AlpacaAccountClient;
import com.cryptotrading.ledger.mapper.AccountBalanceMapper;
import com.cryptotrading.ledger.model.Accounts;
import com.cryptotrading.ledger.model.dto.AlpacaHoldings;
import com.cryptotrading.ledger.model.dto.PlatformInitResult;
import com.cryptotrading.ledger.model.dto.Posting;
import com.cryptotrading.ledger.model.dto.PostingLeg;
import com.cryptotrading.ledger.model.entity.AccountBalance;
import com.cryptotrading.ledger.model.enums.AccountType;
import com.cryptotrading.ledger.model.enums.EntryType;
import com.cryptotrading.ledger.service.PlatformService;
import com.cryptotrading.ledger.service.PostingService;
import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * PLATFORM initialization (P4-T02): PLATFORM's balance rows and one posting {@link EntryType#BALANCE_INIT} through
 * {@link PostingService} (PLATFORM AVAILABLE +qty, EXTERNAL -qty per asset, plus BalanceChanged events), in one
 * transaction. Alpaca is read before
 * the transaction, so no database transaction waits for the network.
 */
@Service
public class PlatformServiceImpl implements PlatformService {

    private static final Logger log = LoggerFactory.getLogger(PlatformServiceImpl.class);

    static final String REF_TYPE = "ALPACA_ACCOUNT";

    private final AlpacaAccountClient alpaca;
    private final AccountBalanceMapper balances;
    private final PostingService postings;
    private final TransactionTemplate transaction;

    public PlatformServiceImpl(
            AlpacaAccountClient alpaca,
            AccountBalanceMapper balances,
            PostingService postings,
            PlatformTransactionManager transactionManager) {
        this.alpaca = alpaca;
        this.balances = balances;
        this.postings = postings;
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
            txId = postings.post(new Posting(EntryType.BALANCE_INIT, REF_TYPE, holdings.accountId(), legs))
                    .txId();
        }
        log.info(
                "PLATFORM initialized from Alpaca account {} (tx {}): {}",
                holdings.accountId(),
                txId,
                holdings.balances());
        return new PlatformInitResult(true, txId, holdings.balances());
    }

    private boolean platformExists() {
        return balances.exists(
                new LambdaQueryWrapper<AccountBalance>().eq(AccountBalance::getUserId, Accounts.PLATFORM_USER_ID));
    }
}
