package com.cryptotrading.ledger.model.entity;

import com.baomidou.mybatisplus.annotation.TableName;
import com.cryptotrading.common.mybatis.entity.BaseEntity;
import java.math.BigDecimal;
import lombok.Getter;
import lombok.Setter;
import org.jspecify.annotations.Nullable;

/**
 * Balance of one account and asset (table {@code account_balance}, key {@code (user_id, asset)}). Changed only by
 * conditional updates in the same transaction as the matching ledger entries.
 */
@Getter
@Setter
@TableName("account_balance")
public class AccountBalance extends BaseEntity {

    private @Nullable String userId;
    private @Nullable String asset;
    private @Nullable BigDecimal available;
    private @Nullable BigDecimal frozen;
}
