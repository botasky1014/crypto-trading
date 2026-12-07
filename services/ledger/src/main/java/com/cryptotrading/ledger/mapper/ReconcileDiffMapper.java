package com.cryptotrading.ledger.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.cryptotrading.ledger.model.entity.ReconcileDiff;
import java.util.List;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Options;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;
import org.jspecify.annotations.Nullable;

/** Table reconcile_diff (design.md 5.4.6). */
@Mapper
public interface ReconcileDiffMapper extends BaseMapper<ReconcileDiff> {

    /** Differences waiting for an admin. */
    @Select("SELECT count(*) FROM reconcile_diff WHERE status = 'OPEN'")
    long countOpen();

    /** Every OPEN difference, locked for the rest of the transaction (a run and a confirmation never overlap). */
    @Select("SELECT * FROM reconcile_diff WHERE status = 'OPEN' ORDER BY asset FOR UPDATE")
    @Options(flushCache = Options.FlushCachePolicy.TRUE, useCache = false)
    List<ReconcileDiff> selectOpenForUpdate();

    /** One difference, locked for the rest of the transaction. */
    @Select("SELECT * FROM reconcile_diff WHERE id = #{id} FOR UPDATE")
    @Options(flushCache = Options.FlushCachePolicy.TRUE, useCache = false)
    @Nullable
    ReconcileDiff selectByIdForUpdate(@Param("id") long id);
}
