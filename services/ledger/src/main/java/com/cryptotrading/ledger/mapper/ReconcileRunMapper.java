package com.cryptotrading.ledger.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.cryptotrading.ledger.model.entity.ReconcileRun;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Select;
import org.jspecify.annotations.Nullable;

/** Table reconcile_run. */
@Mapper
public interface ReconcileRunMapper extends BaseMapper<ReconcileRun> {

    /** The most recent run, if any. */
    @Select("SELECT * FROM reconcile_run ORDER BY id DESC LIMIT 1")
    @Nullable
    ReconcileRun selectLatest();
}
