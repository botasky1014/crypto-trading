package com.cryptotrading.ledger.service.impl;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.cryptotrading.common.core.error.BusinessException;
import com.cryptotrading.common.core.money.Decimals;
import com.cryptotrading.ledger.config.LedgerProperties;
import com.cryptotrading.ledger.exception.LedgerErrorCode;
import com.cryptotrading.ledger.mapper.AccountBalanceMapper;
import com.cryptotrading.ledger.mapper.LedgerEntryMapper;
import com.cryptotrading.ledger.model.Accounts;
import com.cryptotrading.ledger.model.dto.BalanceResponse;
import com.cryptotrading.ledger.model.dto.ProvisionResponse;
import com.cryptotrading.ledger.model.entity.AccountBalance;
import com.cryptotrading.ledger.model.entity.LedgerEntry;
import com.cryptotrading.ledger.model.enums.EntryType;
import com.cryptotrading.ledger.model.enums.FundingStatus;
import com.cryptotrading.ledger.service.LedgerService;
import com.cryptotrading.ledger.service.ProvisionService;
import java.math.BigDecimal;
import java.util.List;
import java.util.Objects;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * Account opening (P4-T04). The user's and PLATFORM's balance rows are locked first (in the posting's lock order),
 * so concurrent or repeated calls for one user allocate at most once; "already provisioned" is the user's ALLOCATE
 * posting with ref_type {@value #REF_PROVISION}.
 */
@Service
public class ProvisionServiceImpl implements ProvisionService {

    static final String REF_PROVISION = "PROVISION";

    private final LedgerService ledger;
    private final AccountBalanceMapper balances;
    private final LedgerEntryMapper entries;
    private final LedgerProperties properties;

    public ProvisionServiceImpl(
            LedgerService ledger,
            AccountBalanceMapper balances,
            LedgerEntryMapper entries,
            LedgerProperties properties) {
        this.ledger = ledger;
        this.balances = balances;
        this.entries = entries;
        this.properties = properties;
    }

    @Override
    @Transactional
    public ProvisionResponse provision(String userId) {
        if (Accounts.PLATFORM_USER_ID.equals(userId)) {
            throw new BusinessException(LedgerErrorCode.INVALID_ACCOUNT, "PLATFORM is not a user account");
        }
        LedgerProperties.Provision settings = properties.getProvision();
        for (String asset : settings.getAssets()) {
            AccountBalance row = new AccountBalance();
            row.setUserId(userId);
            row.setAsset(asset);
            balances.insertIfAbsent(row);
        }
        List<AccountBalance> locked = balances.selectForUpdate(List.of(Accounts.PLATFORM_USER_ID, userId));

        if (alreadyFunded(userId)) {
            return response(userId, FundingStatus.FUNDED, false);
        }
        BigDecimal amount = settings.getAmount();
        BigDecimal platformUsd = locked.stream()
                .filter(b -> Accounts.PLATFORM_USER_ID.equals(b.getUserId()) && Accounts.USD.equals(b.getAsset()))
                .map(b -> Objects.requireNonNull(b.getAvailable()))
                .findFirst()
                .orElse(BigDecimal.ZERO);
        if (Decimals.lt(platformUsd, amount)) {
            return response(userId, FundingStatus.INSUFFICIENT_PLATFORM_FUNDS, false);
        }
        ledger.allocate(userId, amount, REF_PROVISION, userId);
        return response(userId, FundingStatus.FUNDED, true);
    }

    private boolean alreadyFunded(String userId) {
        return entries.exists(new LambdaQueryWrapper<LedgerEntry>()
                .eq(LedgerEntry::getUserId, userId)
                .eq(LedgerEntry::getEntryType, EntryType.ALLOCATE)
                .eq(LedgerEntry::getRefType, REF_PROVISION));
    }

    private ProvisionResponse response(String userId, FundingStatus status, boolean newlyFunded) {
        List<BalanceResponse> current = balances
                .selectList(new LambdaQueryWrapper<AccountBalance>()
                        .eq(AccountBalance::getUserId, userId)
                        .orderByAsc(AccountBalance::getAsset))
                .stream()
                .map(b -> new BalanceResponse(
                        Objects.requireNonNull(b.getAsset()),
                        Objects.requireNonNull(b.getAvailable()),
                        Objects.requireNonNull(b.getFrozen())))
                .toList();
        return new ProvisionResponse(userId, status, newlyFunded, current);
    }
}
