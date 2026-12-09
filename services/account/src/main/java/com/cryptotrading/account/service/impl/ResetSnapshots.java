package com.cryptotrading.account.service.impl;

import com.cryptotrading.account.client.LedgerClient;
import com.cryptotrading.account.mapper.AccountResetMapper;
import com.cryptotrading.account.model.dto.ResetSnapshot;
import com.cryptotrading.account.model.entity.AccountReset;
import com.cryptotrading.account.model.enums.ResetStatus;
import com.cryptotrading.api.ledger.BalanceResponse;
import com.cryptotrading.common.audit.AuditSnapshotProvider;
import java.util.List;
import org.jspecify.annotations.Nullable;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;
import org.springframework.web.client.RestClientException;

/**
 * Snapshots of {@code ACCOUNT_RESET} records (resource id = user id; decided 2026-12-09: one record when the reset
 * starts, one when it finishes). The start record's {@code before} has the current balances and its {@code after}
 * the running reset with the same balances (stored when it started); the finish record's {@code before} has those
 * stored balances and its {@code after} the new ones.
 */
@Component
public class ResetSnapshots implements AuditSnapshotProvider {

    /** Resource type of a user's reset; resource id = user id. */
    public static final String ACCOUNT_RESET = "ACCOUNT_RESET";

    private static final Logger log = LoggerFactory.getLogger(ResetSnapshots.class);

    private final AccountResetMapper resets;
    private final LedgerClient ledger;

    public ResetSnapshots(AccountResetMapper resets, LedgerClient ledger) {
        this.resets = resets;
        this.ledger = ledger;
    }

    @Override
    public String resourceType() {
        return ACCOUNT_RESET;
    }

    @Override
    public @Nullable Object snapshot(String resourceId) {
        AccountReset latest = resets.selectLatest(resourceId);
        List<BalanceResponse> balances;
        if (latest != null && latest.getStatus() == ResetStatus.RUNNING && latest.getBeforeBalances() != null) {
            balances = ResetJson.balances(latest.getBeforeBalances());
        } else {
            balances = current(resourceId);
        }
        return new ResetSnapshot(
                resourceId,
                latest == null ? null : latest.getId(),
                latest == null ? null : latest.getStatus(),
                latest == null ? null : latest.getStep(),
                latest == null ? null : latest.getFundingStatus(),
                balances);
    }

    private @Nullable List<BalanceResponse> current(String userId) {
        try {
            return ledger.balances(userId);
        } catch (RestClientException e) {
            log.warn("No balances for the audit snapshot of user {}: {}", userId, e.toString());
            return null;
        }
    }
}
