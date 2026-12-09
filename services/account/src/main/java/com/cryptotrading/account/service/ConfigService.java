package com.cryptotrading.account.service;

import com.cryptotrading.account.model.dto.ConfigResponse;
import com.cryptotrading.account.model.dto.ConfigSummary;
import com.cryptotrading.account.model.dto.UpdateConfigRequest;
import java.util.List;

/** Admin management of the business configs in Nacos (design.md 5.10, P6-T05). */
public interface ConfigService {

    /** The managed configs, in the order of the whitelist. */
    List<ConfigSummary> list();

    /** One managed config; 403 CONFIG_NOT_MANAGED for any other Data ID. */
    ConfigResponse get(String dataId);

    /**
     * Replaces the content of a managed config, audited as CONFIG_UPDATE. 403 CONFIG_NOT_MANAGED, 400 INVALID_YAML,
     * 409 CONFIG_CHANGED (the md5 differs from the stored one), 503 CONFIG_SERVICE_UNAVAILABLE.
     */
    ConfigResponse update(String dataId, UpdateConfigRequest request);
}
