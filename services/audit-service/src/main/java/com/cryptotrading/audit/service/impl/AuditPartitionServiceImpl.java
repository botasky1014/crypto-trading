package com.cryptotrading.audit.service.impl;

import com.cryptotrading.audit.mapper.AuditChainMapper;
import com.cryptotrading.audit.service.AuditPartitionService;
import java.time.Instant;
import java.time.YearMonth;
import java.time.ZoneOffset;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;

/**
 * Creates monthly partitions through the SECURITY DEFINER function {@code ensure_audit_log_partition} (owned by the
 * schema owner, so the service cannot change the partitions it creates). The writer calls {@link #ensure} before
 * every insert (one database call per month and instance), so a missed job never blocks writing.
 */
@Service
public class AuditPartitionServiceImpl implements AuditPartitionService {

    private static final Logger log = LoggerFactory.getLogger(AuditPartitionServiceImpl.class);

    private final AuditChainMapper chains;
    private final Set<YearMonth> known = ConcurrentHashMap.newKeySet();

    public AuditPartitionServiceImpl(AuditChainMapper chains) {
        this.chains = chains;
    }

    @Override
    public void ensure(Instant at) {
        YearMonth month = YearMonth.from(at.atOffset(ZoneOffset.UTC));
        if (!known.contains(month)) {
            String name = chains.ensurePartition(at);
            known.add(month);
            log.debug("Partition {} of audit_log is in place", name);
        }
    }

    @Override
    public void ensureCurrentAndNext(Instant now) {
        String current = chains.ensurePartition(now);
        String next = chains.ensurePartition(
                now.atOffset(ZoneOffset.UTC).plusMonths(1).toInstant());
        log.info("Partitions {} and {} of audit_log are in place", current, next);
    }
}
