package com.cryptotrading.account.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.cryptotrading.account.model.entity.UserProfile;
import org.apache.ibatis.annotations.Insert;
import org.apache.ibatis.annotations.Mapper;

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
}
