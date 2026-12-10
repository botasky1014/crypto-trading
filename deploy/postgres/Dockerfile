# PostgreSQL for CloudNativePG in k3d (P9-T03): the official CNPG operand image plus the full TimescaleDB build
# (TSL included). CNPG's own extension image `timescaledb-oss` has only the Apache-2.0 part, without continuous
# aggregates, which market-data's daily bars (bar_1d) need (user decision, 2026-12-10).
#
#   docker build -t crypto-trading/postgres:$(cat deploy/postgres/VERSION) deploy/postgres
#
# The tag must start with the PostgreSQL version (CNPG reads the major version from it): VERSION holds
# "<PostgreSQL>-timescaledb-<TimescaleDB>"; change it together with the versions below. deploy/k3d/install-infra.sh
# builds and imports it; CI pushes ghcr.io/<owner>/crypto-trading/postgres:<VERSION>-<commit SHA> (amd64 + arm64).
# Versions: PostgreSQL 18.7 like the Compose image timescale/timescaledb:2.32.1-pg18 (sources:
# ghcr.io/cloudnative-pg/postgresql tags, https://packagecloud.io/timescale/timescaledb trixie packages).
FROM ghcr.io/cloudnative-pg/postgresql:18.7-standard-trixie

ARG TIMESCALEDB_VERSION=2.32.1~debian13-1807

USER root
RUN set -eux; \
    apt-get update; \
    apt-get install -y --no-install-recommends ca-certificates curl gnupg; \
    curl -fsSL https://packagecloud.io/timescale/timescaledb/gpgkey \
      | gpg --dearmor -o /usr/share/keyrings/timescaledb.gpg; \
    echo "deb [signed-by=/usr/share/keyrings/timescaledb.gpg] https://packagecloud.io/timescale/timescaledb/debian/ trixie main" \
      > /etc/apt/sources.list.d/timescaledb.list; \
    apt-get update; \
    apt-get install -y --no-install-recommends \
      "timescaledb-2-postgresql-18=${TIMESCALEDB_VERSION}" \
      "timescaledb-2-loader-postgresql-18=${TIMESCALEDB_VERSION}"; \
    apt-get purge -y --auto-remove curl gnupg; \
    # The package ships the libraries of every earlier 2.x release (~400 MB) for in-place upgrades of old
    # clusters; the k3d cluster is created with this version, so only its own libraries and the loader stay.
    version="${TIMESCALEDB_VERSION%%~*}"; \
    find /usr/lib/postgresql/18/lib -maxdepth 1 -name 'timescaledb-*.so' \
      ! -name "timescaledb-${version}.so" ! -name "timescaledb-tsl-${version}.so" -delete; \
    rm -rf /var/lib/apt/lists/* /etc/apt/sources.list.d/timescaledb.list
# The operand image's user (CNPG runs PostgreSQL as uid 26).
USER 26
