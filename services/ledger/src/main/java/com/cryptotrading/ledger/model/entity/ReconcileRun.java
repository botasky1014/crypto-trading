package com.cryptotrading.ledger.model.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import com.cryptotrading.ledger.model.enums.ReconcileResult;
import com.cryptotrading.ledger.model.enums.ReconcileTrigger;
import java.time.Instant;
import lombok.Getter;
import lombok.Setter;
import org.jspecify.annotations.Nullable;

/** One reconciliation run (table reconcile_run; a log, so no audit columns or version). */
@Getter
@Setter
@TableName("reconcile_run")
public class ReconcileRun {

    @TableId(type = IdType.AUTO)
    private @Nullable Long id;

    private @Nullable Instant startedAt;
    private @Nullable Instant finishedAt;
    private @Nullable ReconcileTrigger triggerType;
    private @Nullable String triggeredBy;
    private @Nullable ReconcileResult result;
    private int diffs;
    private @Nullable String error;
}
