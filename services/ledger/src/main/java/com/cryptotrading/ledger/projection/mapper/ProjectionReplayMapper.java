package com.cryptotrading.ledger.projection.mapper;

import com.cryptotrading.ledger.projection.model.entity.ReplayRow;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Options;
import org.apache.ibatis.annotations.Select;
import org.apache.ibatis.cursor.Cursor;
import org.apache.ibatis.mapping.ResultSetType;

/**
 * The BalanceChanged events of the users' balances rebuilt from the append-only {@code ledger_entry} (rebuild of the
 * read model; user decision 2026-12-09: Kafka keeps ledger.events 7 days, the outbox its rows 3 days). Same content
 * as the events: per posting and balance that changed, the change of available + frozen, the balance after it and its
 * version (the count of changes so far, as {@code account_balance.version}); in posting order, and within a posting
 * by user and asset like the outbox.
 */
@Mapper
public interface ProjectionReplayMapper {

    @Select("""
            SELECT tx_id, user_id, asset, entry_type, ref_type, ref_id, occurred_at, qty_delta,
                   sum(qty_delta) OVER balance AS qty_after,
                   row_number() OVER balance AS balance_version
            FROM (
                SELECT tx_id, user_id, asset, min(entry_type) AS entry_type, min(ref_type) AS ref_type,
                       min(ref_id) AS ref_id, min(created_at) AS occurred_at, sum(amount) AS qty_delta,
                       min(min(id)) OVER (PARTITION BY tx_id) AS tx_order
                FROM ledger_entry
                WHERE user_id <> '0' AND account_type IN ('AVAILABLE', 'FROZEN')
                GROUP BY tx_id, user_id, asset
                HAVING sum(amount) FILTER (WHERE account_type = 'AVAILABLE') <> 0
                    OR sum(amount) FILTER (WHERE account_type = 'FROZEN') <> 0
            ) changes
            WINDOW balance AS (PARTITION BY user_id, asset ORDER BY tx_order)
            ORDER BY tx_order, user_id COLLATE "C", asset COLLATE "C"
            """)
    @Options(resultSetType = ResultSetType.FORWARD_ONLY, fetchSize = 1000)
    Cursor<ReplayRow> replay();
}
