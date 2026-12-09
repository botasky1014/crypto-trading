package com.cryptotrading.account.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.cryptotrading.account.model.entity.AccountReset;
import java.time.Instant;
import java.util.List;
import org.apache.ibatis.annotations.Insert;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Options;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;
import org.apache.ibatis.annotations.Update;
import org.jspecify.annotations.Nullable;

@Mapper
public interface AccountResetMapper extends BaseMapper<AccountReset> {

    /**
     * Inserts the reset unless the user has a running one (partial unique index): concurrent starts create one.
     * The audit columns and {@code version} are filled by common-mybatis, as for {@code insert}.
     *
     * @return 1 if inserted (the id is set), 0 if a reset of the user is running
     */
    @Insert("""
            INSERT INTO account_reset
                (user_id, status, step, sell_round, before_balances, step_results, started_at, heartbeat_at,
                 created_at, created_by, updated_at, updated_by, version)
            VALUES
                (#{userId}, #{status}, #{step}, #{sellRound}, #{beforeBalances}, #{stepResults}, #{startedAt},
                 #{heartbeatAt}, #{createdAt}, #{createdBy}, #{updatedAt}, #{updatedBy}, #{version})
            ON CONFLICT (user_id) WHERE status = 'RUNNING' DO NOTHING
            """)
    @Options(useGeneratedKeys = true, keyProperty = "id", keyColumn = "id")
    int insertIfNoneRunning(AccountReset reset);

    @Select("SELECT * FROM account_reset WHERE user_id = #{userId} ORDER BY id DESC LIMIT 1")
    @Nullable
    AccountReset selectLatest(@Param("userId") String userId);

    /** The instance running the reset is alive. Leaves {@code version} alone (its entity stays current). */
    @Update("UPDATE account_reset SET heartbeat_at = #{now} WHERE id = #{id} AND status = 'RUNNING'")
    int heartbeat(@Param("id") long id, @Param("now") Instant now);

    /** Running resets without a heartbeat since {@code before}: their instance died or gave up waiting. */
    @Select("""
            SELECT * FROM account_reset
            WHERE status = 'RUNNING' AND heartbeat_at < #{before}
            ORDER BY heartbeat_at
            """)
    List<AccountReset> selectStuck(@Param("before") Instant before);

    /**
     * Takes over a stuck reset: only if nobody wrote a heartbeat since it was read. Increments {@code version}, so a
     * slow former runner fails its next step update and stops.
     *
     * @return 1 when this instance runs it now
     */
    @Update("""
            UPDATE account_reset SET heartbeat_at = #{now}, version = version + 1
            WHERE id = #{id} AND status = 'RUNNING' AND heartbeat_at = #{seen}
            """)
    int claim(@Param("id") long id, @Param("seen") Instant seen, @Param("now") Instant now);
}
