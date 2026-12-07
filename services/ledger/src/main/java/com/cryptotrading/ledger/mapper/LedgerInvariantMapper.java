package com.cryptotrading.ledger.mapper;

import java.util.List;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;

/**
 * Checks of the ledger invariants 1–3 (design.md 5.4.1) over the whole tables: each query lists offending rows as
 * text, at most {@code limit}; the count queries give their number.
 */
@Mapper
public interface LedgerInvariantMapper {

    String UNBALANCED_POSTINGS =
            "SELECT tx_id, asset, sum(amount) AS total FROM ledger_entry GROUP BY tx_id, asset HAVING sum(amount) <> 0";

    String NEGATIVE_BALANCES =
            "SELECT user_id, asset, available, frozen FROM account_balance" + " WHERE available < 0 OR frozen < 0";

    String BALANCES_OFF_ENTRIES = """
            SELECT coalesce(b.user_id, e.user_id) AS user_id, coalesce(b.asset, e.asset) AS asset,
                   coalesce(b.available, 0) AS available, coalesce(e.available, 0) AS entries_available,
                   coalesce(b.frozen, 0) AS frozen, coalesce(e.frozen, 0) AS entries_frozen
            FROM account_balance b
            FULL JOIN (
                SELECT user_id, asset,
                       coalesce(sum(amount) FILTER (WHERE account_type = 'AVAILABLE'), 0) AS available,
                       coalesce(sum(amount) FILTER (WHERE account_type = 'FROZEN'), 0) AS frozen
                FROM ledger_entry
                WHERE account_type IN ('AVAILABLE', 'FROZEN')
                GROUP BY user_id, asset
            ) e ON e.user_id = b.user_id AND e.asset = b.asset
            WHERE coalesce(b.available, 0) <> coalesce(e.available, 0)
               OR coalesce(b.frozen, 0) <> coalesce(e.frozen, 0)
            """;

    /** Invariant 1: postings whose entries of an asset do not sum to 0. */
    @Select("SELECT count(*) FROM (" + UNBALANCED_POSTINGS + ") v")
    long countUnbalancedPostings();

    @Select("SELECT concat_ws(' ', 'tx', tx_id, asset, 'sum', total) FROM (" + UNBALANCED_POSTINGS
            + ") v ORDER BY tx_id LIMIT #{limit}")
    List<String> unbalancedPostings(@Param("limit") int limit);

    /** Invariant 2: negative balances (the CHECK constraint should make this impossible). */
    @Select("SELECT count(*) FROM (" + NEGATIVE_BALANCES + ") v")
    long countNegativeBalances();

    @Select("SELECT concat_ws(' ', user_id, asset, 'available', available, 'frozen', frozen) FROM (" + NEGATIVE_BALANCES
            + ") v ORDER BY user_id, asset LIMIT #{limit}")
    List<String> negativeBalances(@Param("limit") int limit);

    /** Invariant 3: balances whose available or frozen differs from the sum of their entries. */
    @Select("SELECT count(*) FROM (" + BALANCES_OFF_ENTRIES + ") v")
    long countBalancesOffEntries();

    @Select("SELECT concat_ws(' ', user_id, asset, 'available', available, 'entries', entries_available, 'frozen',"
            + " frozen, 'entries', entries_frozen) FROM (" + BALANCES_OFF_ENTRIES
            + ") v ORDER BY user_id, asset LIMIT #{limit}")
    List<String> balancesOffEntries(@Param("limit") int limit);
}
