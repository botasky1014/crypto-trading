package com.cryptotrading.account.service.impl;

import com.cryptotrading.account.client.NacosConfigClient;
import com.cryptotrading.account.config.ConfigAdminProperties;
import com.cryptotrading.account.model.dto.ConfigSnapshot;
import com.cryptotrading.common.audit.AuditSnapshotProvider;
import org.jspecify.annotations.Nullable;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

/**
 * Before / after snapshots of {@code CONFIG} audit records: the whole content of a managed config. Nothing for other
 * Data IDs (config-admin may not read them), and nothing when Nacos cannot be read, so the update itself fails and is
 * recorded as a failure instead of failing before the audit.
 */
@Component
public class ConfigSnapshots implements AuditSnapshotProvider {

    /** Resource type of a business config; resource id = Data ID. */
    public static final String CONFIG = "CONFIG";

    private static final Logger log = LoggerFactory.getLogger(ConfigSnapshots.class);

    private final NacosConfigClient nacos;
    private final ConfigAdminProperties properties;

    public ConfigSnapshots(NacosConfigClient nacos, ConfigAdminProperties properties) {
        this.nacos = nacos;
        this.properties = properties;
    }

    @Override
    public String resourceType() {
        return CONFIG;
    }

    @Override
    public @Nullable Object snapshot(String resourceId) {
        if (!properties.getManagedDataIds().contains(resourceId)) {
            return null;
        }
        try {
            return nacos.get(resourceId)
                    .map(c -> new ConfigSnapshot(c.dataId(), c.md5(), c.content()))
                    .orElse(null);
        } catch (NacosConfigClient.NacosException e) {
            log.warn("No audit snapshot of config {}: {}", resourceId, e.getMessage());
            return null;
        }
    }
}
