-- The roles of the Compose database (deploy/compose/postgres/init, scripts/dev.sh DB_ROLES): schema owner "audit"
-- (Flyway), runtime role "audit_app" and Grafana's read-only role "grafana_audit" (P6-T10).
CREATE ROLE audit LOGIN PASSWORD 'audit-owner-pw';
CREATE ROLE audit_app LOGIN PASSWORD 'audit-app-pw';
CREATE ROLE grafana_audit LOGIN PASSWORD 'grafana-audit-pw';
CREATE SCHEMA audit AUTHORIZATION audit;
ALTER ROLE audit SET search_path = audit;
ALTER ROLE audit_app SET search_path = audit;
ALTER ROLE grafana_audit SET search_path = audit;
ALTER ROLE grafana_audit SET default_transaction_read_only = on;
