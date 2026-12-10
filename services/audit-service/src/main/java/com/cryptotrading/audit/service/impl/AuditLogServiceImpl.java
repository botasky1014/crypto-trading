package com.cryptotrading.audit.service.impl;

import com.cryptotrading.audit.mapper.AuditChainMapper;
import com.cryptotrading.audit.mapper.AuditLogMapper;
import com.cryptotrading.audit.model.entity.AuditLogEntry;
import com.cryptotrading.audit.model.entity.ChainHead;
import com.cryptotrading.audit.service.AuditLogService;
import com.cryptotrading.audit.service.AuditPartitionService;
import com.cryptotrading.common.kafka.idempotency.ConsumedEvents;
import com.cryptotrading.common.observability.metrics.AuditMetrics;
import com.cryptotrading.events.audit.AuditEvent;
import java.time.Clock;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;

/**
 * Appends a record in one transaction (design.md 5.9.4): eventId dedupe ({@code consumed_event}) → lock the chain
 * head ({@code SELECT ... FOR UPDATE}) → {@code hash = SHA-256(last_hash + canonical content)} → claim (partition,
 * seq) in {@code audit_chain_seq} (unique) → insert into {@code audit_log} → move the head. Two instances that
 * briefly handle the same partition during a rebalance wait for each other on the head lock, so the chain never
 * forks; the second copy of an event is skipped by the dedupe.
 */
@Service
public class AuditLogServiceImpl implements AuditLogService {

    /** Consumer name in {@code consumed_event}. */
    static final String CONSUMER = "audit-log";

    private final ConsumedEvents consumedEvents;
    private final AuditChainMapper chains;
    private final AuditLogMapper logs;
    private final AuditPartitionService partitions;
    private final AuditMetrics metrics;
    private final Clock clock;

    public AuditLogServiceImpl(
            ConsumedEvents consumedEvents,
            AuditChainMapper chains,
            AuditLogMapper logs,
            AuditPartitionService partitions,
            AuditMetrics metrics,
            ObjectProvider<Clock> clock) {
        this.consumedEvents = consumedEvents;
        this.chains = chains;
        this.logs = logs;
        this.partitions = partitions;
        this.metrics = metrics;
        this.clock = clock.getIfAvailable(Clock::systemUTC);
    }

    @Override
    @Transactional
    public boolean append(int partition, AuditEvent event) {
        if (!consumedEvents.markConsumed(CONSUMER, event.getEventId())) {
            return false;
        }
        Instant recordedAt = clock.instant().truncatedTo(ChronoUnit.MICROS);
        partitions.ensure(recordedAt);

        chains.insertHeadIfAbsent(partition);
        ChainHead head = chains.lockHead(partition);
        long seq = head.seq() + 1;
        AuditLogEntry entry = toEntry(partition, seq, recordedAt, event);
        entry.setPrevHash(head.hash());
        String hash = AuditHashes.hash(head.hash(), entry);
        entry.setHash(hash);

        chains.insertSeq(partition, seq, recordedAt);
        logs.append(entry);
        chains.updateHead(partition, seq, hash);

        TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
            @Override
            public void afterCommit() {
                metrics.recorded(event.getService(), event.getAction(), event.getResult());
            }
        });
        return true;
    }

    static AuditLogEntry toEntry(int partition, long seq, Instant recordedAt, AuditEvent event) {
        AuditLogEntry entry = new AuditLogEntry();
        entry.setPartition(partition);
        entry.setSeq(seq);
        entry.setEventId(event.getEventId());
        entry.setOccurredAt(event.getOccurredAt().truncatedTo(ChronoUnit.MICROS));
        entry.setRecordedAt(recordedAt);
        entry.setService(event.getService());
        entry.setAction(event.getAction());
        entry.setResourceType(event.getResourceType());
        entry.setResourceId(event.getResourceId());
        entry.setActorType(event.getActorType());
        entry.setActorId(event.getActorId());
        entry.setOnBehalfOf(event.getOnBehalfOf());
        entry.setClientIp(event.getClientIp());
        entry.setUserAgent(event.getUserAgent());
        entry.setTraceId(event.getTraceId());
        entry.setResult(event.getResult());
        entry.setErrorCode(event.getErrorCode());
        entry.setBefore(event.getBefore());
        entry.setAfter(event.getAfter());
        entry.setReason(event.getReason());
        return entry;
    }
}
