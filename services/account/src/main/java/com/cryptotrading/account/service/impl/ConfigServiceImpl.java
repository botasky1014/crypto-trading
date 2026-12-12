package com.cryptotrading.account.service.impl;

import com.cryptotrading.account.client.NacosConfigClient;
import com.cryptotrading.account.config.ConfigAdminProperties;
import com.cryptotrading.account.exception.AccountErrorCode;
import com.cryptotrading.account.model.dto.ConfigResponse;
import com.cryptotrading.account.model.dto.ConfigSummary;
import com.cryptotrading.account.model.dto.NacosConfig;
import com.cryptotrading.account.model.dto.UpdateConfigRequest;
import com.cryptotrading.account.service.ConfigService;
import com.cryptotrading.common.audit.Audited;
import com.cryptotrading.common.core.error.BusinessException;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import org.jspecify.annotations.Nullable;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * Business configs in Nacos, changed only here (design.md 5.10, P6-T05). The change itself is in Nacos; the
 * transaction carries the CONFIG_UPDATE record ({@code audit_outbox}), written after Nacos accepted the content.
 * Concurrent edits: the request carries the md5 it started from, checked here and again by Nacos (compare-and-set),
 * decided 2026-12-09.
 */
@Service
public class ConfigServiceImpl implements ConfigService {

    private static final Logger log = LoggerFactory.getLogger(ConfigServiceImpl.class);

    private final NacosConfigClient nacos;
    private final ConfigAdminProperties properties;

    public ConfigServiceImpl(NacosConfigClient nacos, ConfigAdminProperties properties) {
        this.nacos = nacos;
        this.properties = properties;
    }

    @Override
    public List<ConfigSummary> list() {
        requireEnabled();
        return properties.getManagedDataIds().stream()
                .map(dataId -> read(dataId)
                        .map(c -> new ConfigSummary(dataId, true, c.md5(), c.modifiedAt()))
                        .orElseGet(() -> new ConfigSummary(dataId, false, null, null)))
                .toList();
    }

    @Override
    public ConfigResponse get(String dataId) {
        requireEnabled();
        requireManaged(dataId);
        return response(dataId, read(dataId));
    }

    @Override
    @Transactional
    @Audited(
            action = "CONFIG_UPDATE",
            resourceType = ConfigSnapshots.CONFIG,
            resourceId = "#dataId",
            reason = "#request.reason()")
    public ConfigResponse update(String dataId, UpdateConfigRequest request) {
        requireEnabled();
        requireManaged(dataId);
        YamlCheck.requireValid(request.content());
        Optional<NacosConfig> current = read(dataId);
        @Nullable String currentMd5 = current.map(NacosConfig::md5).orElse(null);
        if (!Objects.equals(currentMd5, request.md5())) {
            throw changed(dataId);
        }
        try {
            nacos.publish(dataId, request.content(), currentMd5);
        } catch (NacosConfigClient.NacosConflictException e) {
            throw changed(dataId);
        } catch (NacosConfigClient.NacosException e) {
            throw unavailable(e);
        }
        log.info("Config {} updated: {}", dataId, request.reason());
        return response(dataId, read(dataId));
    }

    private void requireEnabled() {
        if (!properties.isEnabled()) {
            throw new BusinessException(
                    AccountErrorCode.CONFIG_SERVICE_UNAVAILABLE,
                    "The admin config API is off: the configuration is not in Nacos (k8s-native profile)");
        }
    }

    private void requireManaged(String dataId) {
        if (!properties.getManagedDataIds().contains(dataId)) {
            throw new BusinessException(AccountErrorCode.CONFIG_NOT_MANAGED, "Config " + dataId + " is not managed")
                    .withProperty("dataId", dataId);
        }
    }

    private Optional<NacosConfig> read(String dataId) {
        try {
            return nacos.get(dataId);
        } catch (NacosConfigClient.NacosException e) {
            throw unavailable(e);
        }
    }

    private static ConfigResponse response(String dataId, Optional<NacosConfig> config) {
        return config.map(c -> new ConfigResponse(dataId, c.content(), c.md5(), c.modifiedAt()))
                .orElseGet(() -> new ConfigResponse(dataId, null, null, null));
    }

    private static BusinessException changed(String dataId) {
        return new BusinessException(
                        AccountErrorCode.CONFIG_CHANGED,
                        "Config " + dataId + " changed since it was read; read it again")
                .withProperty("dataId", dataId);
    }

    private static BusinessException unavailable(NacosConfigClient.NacosException e) {
        log.warn("Nacos config API failed: {}", e.getMessage());
        return new BusinessException(AccountErrorCode.CONFIG_SERVICE_UNAVAILABLE, "Nacos is not available");
    }
}
