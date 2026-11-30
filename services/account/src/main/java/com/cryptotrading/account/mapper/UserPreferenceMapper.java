package com.cryptotrading.account.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.cryptotrading.account.model.entity.UserPreference;
import org.apache.ibatis.annotations.Insert;
import org.apache.ibatis.annotations.Mapper;

@Mapper
public interface UserPreferenceMapper extends BaseMapper<UserPreference> {

    /**
     * Inserts the preferences unless the user already has them; see {@link
     * UserProfileMapper#insertIfAbsent}.
     *
     * @return 1 if inserted, 0 if they already existed
     */
    @Insert("""
            INSERT INTO user_preference
                (user_id, language, theme, price_color, created_at, created_by, updated_at, updated_by, version)
            VALUES
                (#{userId}, #{language}, #{theme}, #{priceColor}, #{createdAt}, #{createdBy}, #{updatedAt},
                 #{updatedBy}, #{version})
            ON CONFLICT (user_id) DO NOTHING
            """)
    int insertIfAbsent(UserPreference preference);
}
