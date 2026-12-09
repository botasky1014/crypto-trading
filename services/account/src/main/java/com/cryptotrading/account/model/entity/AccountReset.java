package com.cryptotrading.account.model.entity;

import com.baomidou.mybatisplus.annotation.FieldStrategy;
import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableField;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import com.cryptotrading.account.model.enums.FundingStatus;
import com.cryptotrading.account.model.enums.ResetStatus;
import com.cryptotrading.account.model.enums.ResetStep;
import com.cryptotrading.common.mybatis.entity.BaseEntity;
import java.time.Instant;
import lombok.Getter;
import lombok.Setter;
import org.jspecify.annotations.Nullable;

/** Table {@code account_reset}: one self-service reset (design.md 5.1.2, P6-T07). */
@Getter
@Setter
@TableName("account_reset")
public class AccountReset extends BaseEntity {

    @TableId(type = IdType.AUTO)
    private @Nullable Long id;

    private @Nullable String userId;

    private ResetStatus status = ResetStatus.RUNNING;

    private ResetStep step = ResetStep.SET_STATUS;

    private int sellRound;

    /** JSON array of ledger's balances when the reset started. */
    private @Nullable String beforeBalances;

    /** JSON object: step name to what it did. */
    private String stepResults = "{}";

    private @Nullable FundingStatus fundingStatus;

    @TableField(updateStrategy = FieldStrategy.ALWAYS)
    private @Nullable String lastError;

    private @Nullable Instant startedAt;

    private @Nullable Instant heartbeatAt;

    private @Nullable Instant finishedAt;
}
