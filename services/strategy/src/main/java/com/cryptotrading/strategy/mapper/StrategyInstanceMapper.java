package com.cryptotrading.strategy.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.cryptotrading.strategy.model.entity.StrategyInstance;
import java.util.List;
import java.util.Map;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;
import org.jspecify.annotations.Nullable;

/** {@code strategy_instance}. */
@Mapper
public interface StrategyInstanceMapper extends BaseMapper<StrategyInstance> {

    /** The user's instances that are not deleted, oldest first. */
    @Select("SELECT * FROM strategy_instance WHERE user_id = #{userId} AND status <> 'DELETED' ORDER BY id")
    List<StrategyInstance> selectByUser(@Param("userId") String userId);

    /** An instance of the user that is not deleted; null for other users' instances. */
    @Select("SELECT * FROM strategy_instance WHERE id = #{id} AND user_id = #{userId} AND status <> 'DELETED'")
    @Nullable
    StrategyInstance selectOwned(@Param("id") long id, @Param("userId") String userId);

    /**
     * Locks every instance of the user (in id order, so concurrent callers do not deadlock) and returns their
     * statuses: starts of the same user run one after the other, which keeps the running limit exact.
     */
    @Select("SELECT status FROM strategy_instance WHERE user_id = #{userId} ORDER BY id FOR UPDATE")
    List<String> lockStatusesOfUser(@Param("userId") String userId);

    /** Ids of the user's RUNNING instances (pause-all of a reset, P7-T09). */
    @Select("SELECT id FROM strategy_instance WHERE user_id = #{userId} AND status = 'RUNNING' ORDER BY id")
    List<Long> selectRunningIdsOfUser(@Param("userId") String userId);

    /** An instance locked for an update; null when it does not exist. */
    @Select("SELECT * FROM strategy_instance WHERE id = #{id} FOR UPDATE")
    @Nullable
    StrategyInstance selectForUpdate(@Param("id") long id);

    /** Every RUNNING instance (the scheduler splits them among the service instances, P7-T05). */
    @Select("SELECT * FROM strategy_instance WHERE status = 'RUNNING' ORDER BY id")
    List<StrategyInstance> selectRunning();

    /** Signals per instance of the user: instance_id, n. */
    @Select("SELECT s.instance_id, count(*) AS n FROM signal s WHERE s.user_id = #{userId} GROUP BY s.instance_id")
    List<Map<String, Object>> countSignals(@Param("userId") String userId);
}
