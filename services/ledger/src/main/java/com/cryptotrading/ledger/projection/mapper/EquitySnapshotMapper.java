package com.cryptotrading.ledger.projection.mapper;

import com.cryptotrading.ledger.projection.model.entity.EquityPoint;
import java.time.Instant;
import java.util.List;
import org.apache.ibatis.annotations.Insert;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;

/** Table {@code equity_snapshot}: hourly valuation of each user's holdings. */
@Mapper
public interface EquitySnapshotMapper {

    /** One snapshot per user and hour: a second run of the same hour changes nothing. */
    @Insert("""
            INSERT INTO equity_snapshot (user_id, taken_at, equity) VALUES (#{userId}, #{takenAt}, #{equity})
            ON CONFLICT DO NOTHING
            """)
    int insert(EquityPoint point);

    /** The user's snapshots taken at or after {@code from}, oldest first. */
    @Select("""
            SELECT user_id, taken_at, equity FROM equity_snapshot
            WHERE user_id = #{userId} AND taken_at >= #{from} ORDER BY taken_at
            """)
    List<EquityPoint> selectSince(@Param("userId") String userId, @Param("from") Instant from);
}
