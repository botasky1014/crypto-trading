package com.cryptotrading.account.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.cryptotrading.account.model.entity.UserProfile;
import com.cryptotrading.account.model.enums.FundingStatus;
import java.time.Instant;
import org.apache.ibatis.annotations.Insert;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Update;

@Mapper
public interface UserProfileMapper extends BaseMapper<UserProfile> {

    /**
     * Inserts the profile unless one exists for the same user. Concurrent calls for one user wait
     * on the primary key and exactly one of them inserts; the others return 0 without an error, so
     * their transaction stays usable (a failed plain INSERT would abort it in PostgreSQL).
     *
     * <p>The audit columns and {@code version} are filled by common-mybatis, as for {@code insert}.
     *
     * @return 1 if inserted, 0 if the profile already existed
     */
    @Insert("""
            INSERT INTO user_profile
                (user_id, username, email, status, created_at, created_by, updated_at, updated_by, version)
            VALUES
                (#{userId}, #{username}, #{email}, #{status}, #{createdAt}, #{createdBy}, #{updatedAt},
                 #{updatedBy}, #{version})
            ON CONFLICT (user_id) DO NOTHING
            """)
    int insertIfAbsent(UserProfile profile);

    /**
     * Stores the result of the provisioning, only while the status is still PENDING (a concurrent request may have
     * stored it first). Hand-written update: sets the audit columns itself.
     *
     * @return 1 when this call changed it
     */
    @Update("""
            UPDATE user_profile
            SET funding_status = #{status}, updated_at = #{updatedAt}, updated_by = #{updatedBy}, version = version + 1
            WHERE user_id = #{userId} AND funding_status = 'PENDING'
            """)
    int settleFunding(
            @Param("userId") String userId,
            @Param("status") FundingStatus status,
            @Param("updatedAt") Instant updatedAt,
            @Param("updatedBy") String updatedBy);

    /**
     * Marks a user who was left without the opening USD as funded, after an allocation reached them (admin top-up,
     * P4-T06). Only from INSUFFICIENT_PLATFORM_FUNDS: a PENDING user still gets the opening USD on the next visit.
     * Hand-written update: sets the audit columns itself.
     *
     * @return 1 when this call changed it
     */
    @Update("""
            UPDATE user_profile
            SET funding_status = 'FUNDED', updated_at = #{updatedAt}, updated_by = #{updatedBy}, version = version + 1
            WHERE user_id = #{userId} AND funding_status = 'INSUFFICIENT_PLATFORM_FUNDS'
            """)
    int markFunded(
            @Param("userId") String userId,
            @Param("updatedAt") Instant updatedAt,
            @Param("updatedBy") String updatedBy);
}
