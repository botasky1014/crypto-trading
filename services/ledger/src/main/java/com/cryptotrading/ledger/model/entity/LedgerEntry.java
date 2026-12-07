package com.cryptotrading.ledger.model.entity;

import com.baomidou.mybatisplus.annotation.FieldFill;
import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableField;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import com.cryptotrading.ledger.model.enums.AccountType;
import com.cryptotrading.ledger.model.enums.EntryType;
import java.math.BigDecimal;
import java.time.Instant;
import java.util.UUID;
import lombok.Getter;
import lombok.Setter;
import org.jspecify.annotations.Nullable;

/**
 * One ledger entry (table {@code ledger_entry}): append only, so it has no update columns or version. Amounts are
 * debit positive, credit negative; the entries of one {@code txId} sum to 0.
 */
@Getter
@Setter
@TableName("ledger_entry")
public class LedgerEntry {

    @TableId(type = IdType.AUTO)
    private @Nullable Long id;

    private @Nullable UUID txId;
    private @Nullable String userId;
    private @Nullable String asset;
    private @Nullable AccountType accountType;
    private @Nullable BigDecimal amount;
    private @Nullable EntryType entryType;
    private @Nullable String refType;
    private @Nullable String refId;

    @TableField(fill = FieldFill.INSERT)
    private @Nullable Instant createdAt;

    @TableField(fill = FieldFill.INSERT)
    private @Nullable String createdBy;
}
