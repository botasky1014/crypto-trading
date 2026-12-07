package com.cryptotrading.account.model.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import com.cryptotrading.account.model.enums.FundingStatus;
import com.cryptotrading.account.model.enums.UserStatus;
import com.cryptotrading.common.mybatis.entity.BaseEntity;
import lombok.Getter;
import lombok.Setter;
import org.jspecify.annotations.Nullable;

/** Table {@code user_profile}: one row per Keycloak user, created on the first {@code GET /api/me}. */
@Getter
@Setter
@TableName("user_profile")
public class UserProfile extends BaseEntity {

    /** Keycloak {@code sub}. Nullable only because MyBatis creates the object before filling it. */
    @TableId(type = IdType.INPUT)
    private @Nullable String userId;

    private @Nullable String username;

    private @Nullable String email;

    private UserStatus status = UserStatus.ACTIVE;

    /** Set by the database on insert (PENDING), then by the provisioning (P4-T05). */
    private FundingStatus fundingStatus = FundingStatus.PENDING;

    public static UserProfile newActive(String userId, @Nullable String username, @Nullable String email) {
        UserProfile profile = new UserProfile();
        profile.setUserId(userId);
        profile.setUsername(username);
        profile.setEmail(email);
        profile.setStatus(UserStatus.ACTIVE);
        return profile;
    }
}
