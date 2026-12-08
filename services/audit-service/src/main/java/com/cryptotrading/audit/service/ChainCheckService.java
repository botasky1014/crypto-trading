package com.cryptotrading.audit.service;

import com.cryptotrading.audit.model.dto.ChainCheckResult;
import java.util.List;

/** Recomputes the hash chains (design.md 5.9.4: daily check, alert when broken). */
public interface ChainCheckService {

    /** Checks every chain up to its current head, stores the results and updates {@code audit_chain_broken}. */
    List<ChainCheckResult> checkAll();

    /** Reads the latest results into the gauge {@code audit_chain_broken} (every instance reports them). */
    void refreshGauges();
}
