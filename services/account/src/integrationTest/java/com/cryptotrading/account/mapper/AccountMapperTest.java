package com.cryptotrading.account.mapper;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.baomidou.mybatisplus.test.autoconfigure.MybatisPlusTest;
import com.cryptotrading.account.PostgresContainer;
import com.cryptotrading.account.model.entity.UserPreference;
import com.cryptotrading.account.model.entity.UserProfile;
import com.cryptotrading.account.model.enums.Language;
import com.cryptotrading.account.model.enums.PriceColor;
import com.cryptotrading.account.model.enums.Theme;
import com.cryptotrading.account.model.enums.UserStatus;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.jdbc.test.autoconfigure.AutoConfigureTestDatabase;
import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.TestPropertySource;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.postgresql.PostgreSQLContainer;

/** Mapper slice on real PostgreSQL with the service's Flyway schema (P1-T02 / design.md Q7). */
@MybatisPlusTest
@AutoConfigureTestDatabase(replace = AutoConfigureTestDatabase.Replace.NONE)
@Testcontainers
@TestPropertySource(locations = "classpath:no-nacos.properties")
class AccountMapperTest {

    static final String USER_ID = "8d3c5a4e-0b7f-4c1e-9a8b-2f6d1e0c3b4a";
    static final String SYSTEM_ACTOR = "system:account";

    @Container
    @ServiceConnection
    static final PostgreSQLContainer POSTGRES = PostgresContainer.create();

    @Autowired
    UserProfileMapper profileMapper;

    @Autowired
    UserPreferenceMapper preferenceMapper;

    @Autowired
    JdbcTemplate jdbc;

    @Test
    void insertIfAbsentInsertsOnceAndFillsTheAuditColumns() {
        assertThat(profileMapper.insertIfAbsent(UserProfile.newActive(USER_ID, "alice", "alice@example.com")))
                .isEqualTo(1);
        assertThat(profileMapper.insertIfAbsent(UserProfile.newActive(USER_ID, "mallory", "m@example.com")))
                .isZero();

        Map<String, Object> row = jdbc.queryForMap("SELECT * FROM user_profile WHERE user_id = ?", USER_ID);
        assertThat(row)
                .containsEntry("username", "alice")
                .containsEntry("email", "alice@example.com")
                .containsEntry("status", "ACTIVE")
                .containsEntry("created_by", SYSTEM_ACTOR)
                .containsEntry("updated_by", SYSTEM_ACTOR)
                .containsEntry("version", 0L);
        assertThat(row.get("created_at")).isNotNull();
        assertThat(row.get("updated_at")).isNotNull();

        UserProfile loaded = profileMapper.selectById(USER_ID);
        assertThat(loaded.getStatus()).isEqualTo(UserStatus.ACTIVE);
        assertThat(loaded.getCreatedAt()).isNotNull();
    }

    @Test
    void defaultPreferencesAreRedUpWithLanguageAndThemeUnset() {
        profileMapper.insertIfAbsent(UserProfile.newActive(USER_ID, "alice", null));

        assertThat(preferenceMapper.insertIfAbsent(UserPreference.defaults(USER_ID)))
                .isEqualTo(1);
        assertThat(preferenceMapper.insertIfAbsent(UserPreference.defaults(USER_ID)))
                .isZero();

        Map<String, Object> row = jdbc.queryForMap("SELECT * FROM user_preference WHERE user_id = ?", USER_ID);
        assertThat(row)
                .containsEntry("price_color", "RED_UP")
                .containsEntry("language", null)
                .containsEntry("theme", null)
                .containsEntry("created_by", SYSTEM_ACTOR);
    }

    @Test
    void languageIsStoredAsTagAndCanBeResetToNull() {
        profileMapper.insertIfAbsent(UserProfile.newActive(USER_ID, "alice", null));
        preferenceMapper.insertIfAbsent(UserPreference.defaults(USER_ID));

        UserPreference preference = preferenceMapper.selectById(USER_ID);
        preference.setLanguage(Language.ZH_CN);
        preference.setTheme(Theme.DARK);
        preference.setPriceColor(PriceColor.GREEN_UP);
        assertThat(preferenceMapper.updateById(preference)).isEqualTo(1);

        assertThat(jdbc.queryForMap("SELECT language, theme, price_color, version FROM user_preference"))
                .containsEntry("language", "zh-CN")
                .containsEntry("theme", "DARK")
                .containsEntry("price_color", "GREEN_UP")
                .containsEntry("version", 1L);

        UserPreference reloaded =
                jdbc.queryForObject("SELECT version FROM user_preference", (rs, i) -> withVersion(rs.getLong(1)));
        reloaded.setPriceColor(PriceColor.GREEN_UP);
        // language and theme are null: written as NULL (update strategy ALWAYS), not skipped.
        assertThat(preferenceMapper.updateById(reloaded)).isEqualTo(1);
        assertThat(jdbc.queryForMap("SELECT language, theme FROM user_preference"))
                .containsEntry("language", null)
                .containsEntry("theme", null);
    }

    @Test
    void preferencesNeedAProfile() {
        assertThatThrownBy(() -> preferenceMapper.insertIfAbsent(UserPreference.defaults("no-such-user")))
                .isInstanceOf(DataIntegrityViolationException.class);
    }

    private static UserPreference withVersion(long version) {
        UserPreference preference = UserPreference.defaults(USER_ID);
        preference.setVersion(version);
        return preference;
    }
}
