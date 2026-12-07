package com.cryptotrading.ledger.mapper;

import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Select;

/** Table reconcile_diff (design.md 5.4.6). The entity and the writes follow with the reconciliation (P4-T08). */
@Mapper
public interface ReconcileDiffMapper {

    /** Differences waiting for an admin. */
    @Select("SELECT count(*) FROM reconcile_diff WHERE status = 'OPEN'")
    long countOpen();
}
