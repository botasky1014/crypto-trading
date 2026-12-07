package com.cryptotrading.ledger.service.impl;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.extension.plugins.pagination.Page;
import com.cryptotrading.api.ledger.BalanceResponse;
import com.cryptotrading.common.web.paging.PageResponse;
import com.cryptotrading.ledger.mapper.AccountBalanceMapper;
import com.cryptotrading.ledger.mapper.LedgerEntryMapper;
import com.cryptotrading.ledger.model.dto.LedgerEntryView;
import com.cryptotrading.ledger.model.entity.AccountBalance;
import com.cryptotrading.ledger.model.entity.LedgerEntry;
import com.cryptotrading.ledger.model.enums.AccountType;
import com.cryptotrading.ledger.service.BalanceQueryService;
import java.util.List;
import java.util.Locale;
import java.util.Objects;
import org.jspecify.annotations.Nullable;
import org.springframework.stereotype.Service;

/** Read-only queries of a user's balances and entries (P4-T07). */
@Service
public class BalanceQueryServiceImpl implements BalanceQueryService {

    private final AccountBalanceMapper balances;
    private final LedgerEntryMapper entries;

    public BalanceQueryServiceImpl(AccountBalanceMapper balances, LedgerEntryMapper entries) {
        this.balances = balances;
        this.entries = entries;
    }

    @Override
    public List<BalanceResponse> balances(String userId) {
        return balances
                .selectList(new LambdaQueryWrapper<AccountBalance>()
                        .eq(AccountBalance::getUserId, userId)
                        .orderByAsc(AccountBalance::getAsset))
                .stream()
                .map(b -> new BalanceResponse(
                        Objects.requireNonNull(b.getAsset()),
                        Objects.requireNonNull(b.getAvailable()),
                        Objects.requireNonNull(b.getFrozen())))
                .toList();
    }

    @Override
    public PageResponse<LedgerEntryView> entries(String userId, @Nullable String asset, int page, int size) {
        LambdaQueryWrapper<LedgerEntry> query = new LambdaQueryWrapper<LedgerEntry>()
                .eq(LedgerEntry::getUserId, userId)
                .in(LedgerEntry::getAccountType, AccountType.AVAILABLE, AccountType.FROZEN)
                .eq(asset != null, LedgerEntry::getAsset, asset == null ? null : asset.toUpperCase(Locale.ROOT))
                .orderByDesc(LedgerEntry::getId);
        Page<LedgerEntry> result = entries.selectPage(Page.of(page, size), query);
        List<LedgerEntryView> items =
                result.getRecords().stream().map(BalanceQueryServiceImpl::view).toList();
        return new PageResponse<>(items, page, size, result.getTotal());
    }

    private static LedgerEntryView view(LedgerEntry e) {
        return new LedgerEntryView(
                Objects.requireNonNull(e.getId()),
                Objects.requireNonNull(e.getTxId()),
                Objects.requireNonNull(e.getAsset()),
                Objects.requireNonNull(e.getAccountType()),
                Objects.requireNonNull(e.getAmount()),
                Objects.requireNonNull(e.getEntryType()),
                e.getRefType(),
                e.getRefId(),
                Objects.requireNonNull(e.getCreatedAt()));
    }
}
