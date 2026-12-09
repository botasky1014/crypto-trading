-- Grafana's audit dashboard (P6-T10) reads through ${readerUser}: read-only (the role also defaults to read-only
-- transactions) and only the metadata. Snapshots (before / after), client IP and user agent stay out: reads in
-- Grafana are not audited, unlike the admin search of audit-service (AUDIT_QUERY). Column privileges on the
-- partitioned table cover every partition, including the ones created later.
GRANT USAGE ON SCHEMA audit TO ${readerUser};
GRANT SELECT (partition, seq, event_id, occurred_at, recorded_at, service, action, resource_type, resource_id,
              actor_type, actor_id, on_behalf_of, trace_id, result, error_code, reason)
    ON audit_log TO ${readerUser};
GRANT SELECT ON audit_chain_check, audit_chain_head, audit_chain_anchor TO ${readerUser};
