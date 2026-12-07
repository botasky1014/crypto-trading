package com.cryptotrading.ledger.model.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import com.cryptotrading.common.mybatis.entity.BaseEntity;
import com.cryptotrading.ledger.model.enums.ReconcileDiffStatus;
import java.math.BigDecimal;
import java.time.Instant;
import lombok.Getter;
import lombok.Setter;
import org.jspecify.annotations.Nullable;

/** A difference between the ledger and the Alpaca account for one asset (design.md 5.4.6). */
@Getter
@Setter
@TableName("reconcile_diff")
public class ReconcileDiff extends BaseEntity {

    @TableId(type = IdType.AUTO)
    private @Nullable Long id;

    private @Nullable String asset;
    /** Σ(available + frozen) of all accounts, PLATFORM included, at the last run that saw the difference. */
    private @Nullable BigDecimal localTotal;
    /** The Alpaca account's balance of the asset at that run. */
    private @Nullable BigDecimal remoteTotal;
    /** remoteTotal − localTotal: what a confirmation books to PLATFORM. */
    private @Nullable BigDecimal diff;

    private @Nullable Instant detectedAt;
    private @Nullable Instant lastSeenAt;
    private @Nullable ReconcileDiffStatus status;
    private @Nullable String reason;
    private @Nullable Instant confirmedAt;
    private @Nullable Instant resolvedAt;
}
