package com.cryptotrading.ledger.service.impl;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.cryptotrading.api.ledger.BalanceResponse;
import com.cryptotrading.common.audit.AuditSnapshotProvider;
import com.cryptotrading.ledger.mapper.AccountBalanceMapper;
import com.cryptotrading.ledger.mapper.BalanceFreezeMapper;
import com.cryptotrading.ledger.mapper.ReconcileDiffMapper;
import com.cryptotrading.ledger.model.Accounts;
import com.cryptotrading.ledger.model.dto.BalanceSnapshot;
import com.cryptotrading.ledger.model.dto.FreezeSnapshot;
import com.cryptotrading.ledger.model.dto.ReconcileDiffSnapshot;
import com.cryptotrading.ledger.model.entity.AccountBalance;
import com.cryptotrading.ledger.model.entity.BalanceFreeze;
import com.cryptotrading.ledger.model.entity.ReconcileDiff;
import java.util.List;
import java.util.Objects;
import org.jspecify.annotations.Nullable;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/** The audit snapshot providers of ledger (P6-T04), one per resource type. */
@Configuration(proxyBeanMethods = false)
public class LedgerSnapshots {

    /** An account's balances; resource id = user id (PLATFORM {@code 0}). */
    public static final String BALANCE = "BALANCE";

    /** The freeze of an order; resource id = order id. */
    public static final String FREEZE = "FREEZE";

    /** A reconciliation difference; resource id = its id. */
    public static final String RECONCILE_DIFF = "RECONCILE_DIFF";

    @Bean
    AuditSnapshotProvider balanceSnapshots(AccountBalanceMapper balances) {
        return provider(BALANCE, userId -> {
            List<BalanceResponse> rows = balances(balances, userId);
            return rows.isEmpty() ? null : new BalanceSnapshot(userId, rows);
        });
    }

    @Bean
    AuditSnapshotProvider freezeSnapshots(BalanceFreezeMapper freezes, AccountBalanceMapper balances) {
        return provider(FREEZE, id -> {
            BalanceFreeze freeze = freezes.selectOne(
                    new LambdaQueryWrapper<BalanceFreeze>().eq(BalanceFreeze::getOrderId, Long.parseLong(id)));
            if (freeze == null) {
                return null;
            }
            String userId = Objects.requireNonNull(freeze.getUserId());
            String asset = Objects.requireNonNull(freeze.getAsset());
            return new FreezeSnapshot(
                    Objects.requireNonNull(freeze.getOrderId()),
                    userId,
                    asset,
                    Objects.requireNonNull(freeze.getAmount()),
                    Objects.requireNonNull(freeze.getConsumed()),
                    Objects.requireNonNull(freeze.getReleased()),
                    Objects.requireNonNull(freeze.getStatus()),
                    balance(balances, userId, asset));
        });
    }

    @Bean
    AuditSnapshotProvider reconcileDiffSnapshots(ReconcileDiffMapper diffs, AccountBalanceMapper balances) {
        return provider(RECONCILE_DIFF, id -> {
            ReconcileDiff diff = diffs.selectById(Long.parseLong(id));
            return diff == null
                    ? null
                    : new ReconcileDiffSnapshot(
                            ReconcileServiceImpl.view(diff),
                            balance(balances, Accounts.PLATFORM_USER_ID, Objects.requireNonNull(diff.getAsset())));
        });
    }

    private static List<BalanceResponse> balances(AccountBalanceMapper balances, String userId) {
        return balances
                .selectList(new LambdaQueryWrapper<AccountBalance>()
                        .eq(AccountBalance::getUserId, userId)
                        .orderByAsc(AccountBalance::getAsset))
                .stream()
                .map(LedgerSnapshots::response)
                .toList();
    }

    private static @Nullable BalanceResponse balance(AccountBalanceMapper balances, String userId, String asset) {
        AccountBalance row = balances.selectOne(new LambdaQueryWrapper<AccountBalance>()
                .eq(AccountBalance::getUserId, userId)
                .eq(AccountBalance::getAsset, asset));
        return row == null ? null : response(row);
    }

    private static BalanceResponse response(AccountBalance b) {
        return new BalanceResponse(
                Objects.requireNonNull(b.getAsset()),
                Objects.requireNonNull(b.getAvailable()),
                Objects.requireNonNull(b.getFrozen()));
    }

    private static AuditSnapshotProvider provider(String type, Snapshot snapshot) {
        return new AuditSnapshotProvider() {
            @Override
            public String resourceType() {
                return type;
            }

            @Override
            public @Nullable Object snapshot(String resourceId) {
                return snapshot.read(resourceId);
            }
        };
    }

    @FunctionalInterface
    private interface Snapshot {
        @Nullable
        Object read(String resourceId);
    }
}
