package com.cryptotrading.ledger;

import com.cryptotrading.events.audit.AuditEvent;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.util.List;
import org.springframework.jdbc.core.JdbcTemplate;

/** The audit records in audit_outbox (delivery is off in the tests). */
public final class AuditRecords {

    private AuditRecords() {}

    /** Records of one resource, in the order they were written. */
    public static List<AuditEvent> of(JdbcTemplate jdbc, String resourceType, String resourceId) {
        return jdbc.query(
                "SELECT payload FROM audit_outbox WHERE msg_key = ? ORDER BY id",
                (rs, row) -> {
                    try {
                        return AuditEvent.getDecoder().decode(rs.getBytes("payload"));
                    } catch (IOException e) {
                        throw new UncheckedIOException(e);
                    }
                },
                resourceType + ":" + resourceId);
    }
}
