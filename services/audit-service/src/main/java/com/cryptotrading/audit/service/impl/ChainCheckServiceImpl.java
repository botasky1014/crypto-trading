package com.cryptotrading.audit.service.impl;

import com.cryptotrading.audit.mapper.AuditChainMapper;
import com.cryptotrading.audit.mapper.AuditLogMapper;
import com.cryptotrading.audit.model.dto.ChainCheckResult;
import com.cryptotrading.audit.model.entity.AuditLogEntry;
import com.cryptotrading.audit.model.entity.ChainHead;
import com.cryptotrading.audit.service.ChainCheckService;
import com.cryptotrading.common.observability.metrics.AuditMetrics;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;

/**
 * Walks every chain from its anchor (seq 1 and 64 zeros, or the last archived record) to the head read at the start:
 * sequence numbers must follow each other, each {@code prev_hash} must be the previous {@code hash}, each {@code
 * hash} must match the record's content, and the last record must be the head. The first deviation is the broken
 * position (logged as ERROR with partition and seq, stored in {@code audit_chain_check}, gauge {@code
 * audit_chain_broken = 1}). Records appended during the check are left for the next one.
 */
@Service
public class ChainCheckServiceImpl implements ChainCheckService {

    private static final Logger log = LoggerFactory.getLogger(ChainCheckServiceImpl.class);

    static final int PAGE = 1000;

    private final AuditChainMapper chains;
    private final AuditLogMapper logs;
    private final AuditMetrics metrics;

    public ChainCheckServiceImpl(AuditChainMapper chains, AuditLogMapper logs, AuditMetrics metrics) {
        this.chains = chains;
        this.logs = logs;
        this.metrics = metrics;
    }

    @Override
    public List<ChainCheckResult> checkAll() {
        UUID runId = UUID.randomUUID();
        List<ChainCheckResult> results = new ArrayList<>();
        for (ChainHead head : chains.heads()) {
            ChainCheckResult result = check(head);
            chains.insertCheck(
                    runId,
                    result.partition(),
                    result.ok(),
                    result.recordsChecked(),
                    result.lastSeq(),
                    result.brokenSeq(),
                    result.detail());
            if (result.ok()) {
                log.info(
                        "Audit hash chain of partition {} is intact ({} records up to seq {})",
                        result.partition(),
                        result.recordsChecked(),
                        result.lastSeq());
            } else {
                log.error(
                        "Audit hash chain of partition {} is BROKEN at seq {}: {}",
                        result.partition(),
                        result.brokenSeq(),
                        result.detail());
            }
            results.add(result);
        }
        refreshGauges();
        return results;
    }

    @Override
    public void refreshGauges() {
        metrics.chainsBroken(chains.brokenPartitions());
    }

    ChainCheckResult check(ChainHead head) {
        int partition = head.partition();
        ChainHead anchor = chains.anchor(partition);
        ChainHead start = anchor == null ? ChainHead.genesis(partition) : anchor;
        long expectedSeq = start.seq() + 1;
        String prevHash = start.hash();
        long checked = 0;
        while (true) {
            List<AuditLogEntry> page = logs.chainPage(partition, expectedSeq - 1, head.seq(), PAGE);
            if (page.isEmpty()) {
                break;
            }
            for (AuditLogEntry entry : page) {
                checked++;
                if (entry.getSeq() != expectedSeq) {
                    return broken(
                            head, checked, expectedSeq, "record missing (next record has seq " + entry.getSeq() + ")");
                }
                if (!prevHash.equals(entry.getPrevHash())) {
                    return broken(head, checked, expectedSeq, "prev_hash does not match the previous record");
                }
                String hash = AuditHashes.hash(prevHash, entry);
                if (!hash.equals(entry.getHash())) {
                    return broken(head, checked, expectedSeq, "content does not match its hash");
                }
                prevHash = hash;
                expectedSeq++;
            }
        }
        if (expectedSeq - 1 != head.seq()) {
            return broken(head, checked, expectedSeq, "records missing up to the head (seq " + head.seq() + ")");
        }
        if (!prevHash.equals(head.hash())) {
            return broken(head, checked, head.seq(), "last record does not match the chain head");
        }
        return new ChainCheckResult(partition, true, checked, head.seq(), null, null);
    }

    private static ChainCheckResult broken(ChainHead head, long checked, long seq, String detail) {
        return new ChainCheckResult(head.partition(), false, checked, head.seq(), seq, detail);
    }
}
