package com.cryptotrading.risk.listener;

import com.cryptotrading.risk.config.RiskProperties;
import com.cryptotrading.risk.service.RiskConfigAuditService;
import org.springframework.cloud.context.environment.EnvironmentChangeEvent;
import org.springframework.context.event.EventListener;
import org.springframework.stereotype.Component;

/** Nacos changed properties (risk.yaml refresh): records the rule parameters that changed (P6-T05). */
@Component
public class RiskConfigChangeListener {

    private final RiskConfigAuditService audit;

    public RiskConfigChangeListener(RiskConfigAuditService audit) {
        this.audit = audit;
    }

    @EventListener
    public void onChange(EnvironmentChangeEvent event) {
        if (event.getKeys().stream().anyMatch(key -> key.startsWith(RiskProperties.PREFIX + "."))) {
            audit.environmentChanged();
        }
    }
}
