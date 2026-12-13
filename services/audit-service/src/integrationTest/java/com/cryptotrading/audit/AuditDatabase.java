package com.cryptotrading.audit;

import java.util.LinkedHashMap;
import java.util.Map;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.SingleConnectionDataSource;
import org.testcontainers.postgresql.PostgreSQLContainer;
import org.testcontainers.utility.DockerImageName;

/**
 * One PostgreSQL for every audit-service integration test (started once per test JVM) with the roles of Compose:
 * Flyway runs as the schema owner {@code audit}, the service as {@code audit_app}, Grafana as {@code grafana_audit}
 * (audit-roles.sql). {@link
 * #superuser()} plays the database administrator who tampers with records.
 */
public final class AuditDatabase {

    public static final String OWNER = "audit";
    public static final String OWNER_PASSWORD = "audit-owner-pw";
    public static final String APP = "audit_app";
    public static final String APP_PASSWORD = "audit-app-pw";
    /** Grafana's read-only role (P6-T10). */
    public static final String READER = "grafana_audit";

    public static final String READER_PASSWORD = "grafana-audit-pw";

    static final PostgreSQLContainer POSTGRES = new PostgreSQLContainer(
                    DockerImageName.parse("timescale/timescaledb:2.32.1-pg18").asCompatibleSubstituteFor("postgres"))
            .withInitScript("audit-roles.sql");

    static {
        POSTGRES.start();
    }

    private AuditDatabase() {}

    /** Database settings of a test audit-service; Nacos off, nothing reaches a real endpoint. */
    public static Map<String, Object> properties() {
        Map<String, Object> properties = new LinkedHashMap<>();
        properties.put("spring.datasource.url", POSTGRES.getJdbcUrl());
        properties.put("spring.datasource.username", APP);
        properties.put("spring.datasource.password", APP_PASSWORD);
        properties.put("spring.flyway.user", OWNER);
        properties.put("spring.flyway.password", OWNER_PASSWORD);
        properties.put("spring.cloud.nacos.config.enabled", "false");
        properties.put("spring.cloud.nacos.discovery.enabled", "false");
        properties.put("spring.config.on-not-found", "ignore");
        return properties;
    }

    /** One connection (session settings such as session_replication_role stay for the next statement). */
    public static JdbcTemplate as(String user, String password) {
        JdbcTemplate jdbc =
                new JdbcTemplate(new SingleConnectionDataSource(POSTGRES.getJdbcUrl(), user, password, true));
        jdbc.execute("SET search_path = audit");
        return jdbc;
    }

    public static JdbcTemplate superuser() {
        return as(POSTGRES.getUsername(), POSTGRES.getPassword());
    }

    public static JdbcTemplate app() {
        return as(APP, APP_PASSWORD);
    }

    public static JdbcTemplate reader() {
        return as(READER, READER_PASSWORD);
    }

    public static JdbcTemplate owner() {
        return as(OWNER, OWNER_PASSWORD);
    }

    /**
     * Empties every table as the superuser with triggers off (the append-only triggers refuse it otherwise). Not
     * shedlock: release locks with UPDATE (ShedLock's provider remembers its rows).
     */
    public static void truncate() {
        JdbcTemplate admin = superuser();
        // Before the first service instance has migrated the schema there is nothing to empty (test class order).
        if (admin.queryForObject("SELECT to_regclass('audit.audit_log') IS NULL", Boolean.class)) {
            return;
        }
        admin.execute("SET session_replication_role = replica");
        admin.execute("TRUNCATE audit_log, audit_chain_seq, audit_chain_head, audit_chain_anchor, audit_chain_check,"
                + " consumed_event, audit_outbox");
        admin.execute("SET session_replication_role = origin");
        admin.update("UPDATE shedlock SET lock_until = locked_at");
    }
}
