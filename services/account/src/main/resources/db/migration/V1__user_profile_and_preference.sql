-- User profile (one row per Keycloak user) and UI preferences (design.md 6.1, 5.1.1).
-- user_id is the Keycloak `sub` of the access token.

CREATE TABLE user_profile (
    user_id    VARCHAR(64)  PRIMARY KEY,
    -- Copied from the token (preferred_username, email) and refreshed when they change in Keycloak.
    username   VARCHAR(255),
    email      VARCHAR(255),
    -- RESETTING while a self-service reset runs (design.md 5.1.2, P6).
    status     VARCHAR(16)  NOT NULL DEFAULT 'ACTIVE'
        CONSTRAINT user_profile_status_check CHECK (status IN ('ACTIVE', 'RESETTING')),
    created_at TIMESTAMPTZ  NOT NULL,
    created_by VARCHAR(64)  NOT NULL,
    updated_at TIMESTAMPTZ  NOT NULL,
    updated_by VARCHAR(64)  NOT NULL,
    version    BIGINT       NOT NULL DEFAULT 0
);

CREATE TABLE user_preference (
    user_id     VARCHAR(64) PRIMARY KEY REFERENCES user_profile (user_id),
    -- NULL = not chosen yet: the frontend follows the browser language / system theme.
    language    VARCHAR(16)
        CONSTRAINT user_preference_language_check CHECK (language IN ('zh-CN', 'en-US')),
    theme       VARCHAR(16)
        CONSTRAINT user_preference_theme_check CHECK (theme IN ('LIGHT', 'DARK')),
    -- Red for rising prices by default (design.md 12.2).
    price_color VARCHAR(16) NOT NULL DEFAULT 'RED_UP'
        CONSTRAINT user_preference_price_color_check CHECK (price_color IN ('RED_UP', 'GREEN_UP')),
    created_at  TIMESTAMPTZ NOT NULL,
    created_by  VARCHAR(64) NOT NULL,
    updated_at  TIMESTAMPTZ NOT NULL,
    updated_by  VARCHAR(64) NOT NULL,
    version     BIGINT      NOT NULL DEFAULT 0
);
