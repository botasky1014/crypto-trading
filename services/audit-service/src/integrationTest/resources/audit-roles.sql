-- The roles of the Compose database (deploy/compose/postgres/init, scripts/dev.sh DB_ROLES): schema owner "audit"
-- (Flyway) and runtime role "audit_app".
CREATE ROLE audit LOGIN PASSWORD 'audit-owner-pw';
CREATE ROLE audit_app LOGIN PASSWORD 'audit-app-pw';
CREATE SCHEMA audit AUTHORIZATION audit;
ALTER ROLE audit SET search_path = audit;
ALTER ROLE audit_app SET search_path = audit;
