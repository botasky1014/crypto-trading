package com.cryptotrading.ledger.service.impl;

import com.cryptotrading.ledger.config.LedgerProperties;
import com.cryptotrading.ledger.mapper.AccountBalanceMapper;
import com.cryptotrading.ledger.mapper.ReconcileDiffMapper;
import com.cryptotrading.ledger.mapper.ReconcileRunMapper;
import com.cryptotrading.ledger.model.Accounts;
import com.cryptotrading.ledger.model.dto.AssetTotals;
import com.cryptotrading.ledger.model.dto.PlatformOverview;
import com.cryptotrading.ledger.model.dto.PlatformOverview.PlatformAsset;
import com.cryptotrading.ledger.model.entity.ReconcileRun;
import com.cryptotrading.ledger.service.PlatformQueryService;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.util.List;
import java.util.Objects;
import org.springframework.stereotype.Service;

/**
 * The platform's funds (P4-T07). "Allocated" is what the users hold now (decided 2026-12-07); the openings left use
 * the current {@code ledger.provision.amount}; the reconciliation state is the last run and the OPEN differences.
 */
@Service
public class PlatformQueryServiceImpl implements PlatformQueryService {

    private final AccountBalanceMapper balances;
    private final ReconcileDiffMapper diffs;
    private final ReconcileRunMapper runs;
    private final LedgerProperties properties;

    public PlatformQueryServiceImpl(
            AccountBalanceMapper balances,
            ReconcileDiffMapper diffs,
            ReconcileRunMapper runs,
            LedgerProperties properties) {
        this.balances = balances;
        this.diffs = diffs;
        this.runs = runs;
        this.properties = properties;
    }

    @Override
    public PlatformOverview overview() {
        List<PlatformAsset> assets = balances.assetTotals().stream()
                .map(PlatformQueryServiceImpl::asset)
                .toList();
        BigDecimal amount = properties.getProvision().getAmount();
        BigDecimal platformUsd = assets.stream()
                .filter(a -> Accounts.USD.equals(a.asset()))
                .map(PlatformAsset::platformAvailable)
                .findFirst()
                .orElse(BigDecimal.ZERO);
        long openingsLeft = amount.signum() > 0
                ? platformUsd.divide(amount, 0, RoundingMode.DOWN).longValueExact()
                : 0;
        ReconcileRun last = runs.selectLatest();
        PlatformOverview.Reconcile reconcile = new PlatformOverview.Reconcile(
                last == null ? null : last.getFinishedAt(),
                last == null || last.getResult() == null
                        ? null
                        : last.getResult().name(),
                diffs.countOpen());
        return new PlatformOverview(assets, amount, openingsLeft, reconcile);
    }

    private static PlatformAsset asset(AssetTotals row) {
        return new PlatformAsset(
                Objects.requireNonNull(row.getAsset()),
                Objects.requireNonNull(row.getPlatformAvailable()),
                Objects.requireNonNull(row.getPlatformFrozen()),
                Objects.requireNonNull(row.getAllocated()),
                row.getUsers());
    }
}
