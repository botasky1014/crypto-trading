package com.cryptotrading.strategy;

import org.testcontainers.postgresql.PostgreSQLContainer;
import org.testcontainers.utility.DockerImageName;

/** PostgreSQL test containers with the image of Compose {@code core}. */
public final class PostgresContainer {

    private PostgresContainer() {}

    public static PostgreSQLContainer create() {
        return new PostgreSQLContainer(
                DockerImageName.parse("timescale/timescaledb:2.32.1-pg18").asCompatibleSubstituteFor("postgres"));
    }
}
