package com.cryptotrading.risk.service;

/** Audit of rule parameter changes (design.md 5.9.1 RISK_RULE_APPLIED, P6-T05). */
public interface RiskConfigAuditService {

    /**
     * Called after Nacos changed properties: compares the rule parameters now in the environment with the ones last
     * seen and records RISK_RULE_APPLIED (old and new values) when any differs.
     */
    void environmentChanged();
}
