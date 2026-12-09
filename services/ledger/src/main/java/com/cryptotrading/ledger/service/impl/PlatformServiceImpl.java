package com.cryptotrading.ledger.service.impl;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.cryptotrading.common.audit.AuditContext;
import com.cryptotrading.ledger.client.AlpacaAccountClient;
import com.cryptotrading.ledger.mapper.AccountBalanceMapper;
import com.cryptotrading.ledger.model.Accounts;
import com.cryptotrading.ledger.model.dto.AlpacaHoldings;
import com.cryptotrading.ledger.model.dto.PlatformInitResult;
import com.cryptotrading.ledger.model.entity.AccountBalance;
import com.cryptotrading.ledger.model.enums.EntryType;
import com.cryptotrading.ledger.service.PlatformService;
import com.cryptotrading.ledger.service.PostingService;
import org.springframework.stereotype.Service;

/**
 * PLATFORM initialization (P4-T02): PLATFORM's balance rows and one posting {@link EntryType#BALANCE_INIT} through
 * {@link PostingService} (PLATFORM AVAILABLE +qty, EXTERNAL -qty per asset, plus BalanceChanged events), in one
 * transaction, audited as BALANCE_INIT by {@value #AUDIT_ACTOR}. Alpaca is read before
 * the transaction, so no database transaction waits for the network.
 */
@Service
public class PlatformServiceImpl implements PlatformService {

    static final String REF_TYPE = "ALPACA_ACCOUNT";

    /** Actor of the BALANCE_INIT record, whoever triggers the initialization (startup job, tests). */
    static final String AUDIT_ACTOR = AuditContext.SYSTEM_PREFIX + "ledger-platform-init";

    private final AlpacaAccountClient alpaca;
    private final AccountBalanceMapper balances;
    private final PlatformRecords records;

    public PlatformServiceImpl(AlpacaAccountClient alpaca, AccountBalanceMapper balances, PlatformRecords records) {
        this.alpaca = alpaca;
        this.balances = balances;
        this.records = records;
    }

    @Override
    public PlatformInitResult initializeFromAlpaca() {
        if (platformExists(balances)) {
            return PlatformInitResult.alreadyInitialized();
        }
        AlpacaHoldings holdings = alpaca.holdings();
        holdings.balances().forEach((asset, qty) -> {
            if (qty.signum() < 0) {
                throw new IllegalStateException("Alpaca reports a negative " + asset + " balance: " + qty);
            }
        });
        return AuditContext.callAsSystem(AUDIT_ACTOR, () -> records.initialize(holdings));
    }

    static boolean platformExists(AccountBalanceMapper balances) {
        return balances.exists(
                new LambdaQueryWrapper<AccountBalance>().eq(AccountBalance::getUserId, Accounts.PLATFORM_USER_ID));
    }
}
