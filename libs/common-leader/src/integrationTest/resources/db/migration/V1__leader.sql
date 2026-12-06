-- Same as src/main/resources/db/fragments/leader.sql (what a service copies into its migration).
-- Leader election (design.md 5.2.2; libs/common-leader). Copy into the Flyway migration of every service
-- that uses common-leader.

-- Spring Integration's JDBC lock table, exactly as in spring-integration-jdbc 7.1.3
-- (org/springframework/integration/jdbc/schema-postgresql.sql). Its queries pass timestamps without time
-- zone in UTC (LocalDateTime.now(ZoneOffset.UTC)), so the column types stay as Spring Integration defines them.
CREATE TABLE INT_LOCK (
    LOCK_KEY      CHAR(36)     NOT NULL,
    REGION        VARCHAR(100) NOT NULL,
    CLIENT_ID     CHAR(36),
    CREATED_DATE  TIMESTAMP    NOT NULL,
    EXPIRED_AFTER TIMESTAMP    NOT NULL,
    CONSTRAINT INT_LOCK_PK PRIMARY KEY (LOCK_KEY, REGION)
);

-- Fencing epoch per role: incremented every time an instance becomes leader. Written into the messages the
-- leader sends (Kafka header x-leader-epoch); receivers drop messages of an older epoch.
CREATE TABLE leader_epoch (
    role       VARCHAR(64)  PRIMARY KEY,
    epoch      BIGINT       NOT NULL,
    -- Instance that holds this epoch: <host>:<pid>/<lock client id>.
    leader_id  VARCHAR(255) NOT NULL,
    granted_at TIMESTAMPTZ  NOT NULL
);
