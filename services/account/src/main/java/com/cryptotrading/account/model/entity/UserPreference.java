package com.cryptotrading.account.model.entity;

import com.baomidou.mybatisplus.annotation.FieldStrategy;
import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableField;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import com.cryptotrading.account.model.enums.Language;
import com.cryptotrading.account.model.enums.PriceColor;
import com.cryptotrading.account.model.enums.Theme;
import com.cryptotrading.common.mybatis.entity.BaseEntity;
import lombok.Getter;
import lombok.Setter;
import org.jspecify.annotations.Nullable;

/** Table {@code user_preference}: UI preferences of one user. */
@Getter
@Setter
@TableName("user_preference")
public class UserPreference extends BaseEntity {

    @TableId(type = IdType.INPUT)
    private @Nullable String userId;

    /**
     * {@code null} = not chosen: the frontend follows the browser language. Always written by
     * {@code updateById} (MyBatis-Plus skips null fields by default), so it can be reset to null.
     */
    @TableField(updateStrategy = FieldStrategy.ALWAYS)
    private @Nullable Language language;

    /** {@code null} = not chosen: the frontend follows the system theme. */
    @TableField(updateStrategy = FieldStrategy.ALWAYS)
    private @Nullable Theme theme;

    private PriceColor priceColor = PriceColor.DEFAULT;

    public static UserPreference defaults(String userId) {
        UserPreference preference = new UserPreference();
        preference.setUserId(userId);
        preference.setPriceColor(PriceColor.DEFAULT);
        return preference;
    }
}
