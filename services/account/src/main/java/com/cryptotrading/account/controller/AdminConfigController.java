package com.cryptotrading.account.controller;

import com.cryptotrading.account.model.dto.ConfigResponse;
import com.cryptotrading.account.model.dto.ConfigSummary;
import com.cryptotrading.account.model.dto.UpdateConfigRequest;
import com.cryptotrading.account.service.ConfigService;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import java.util.List;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/** Business configs in Nacos (design.md 5.10, 7.1, P6-T05); role {@code admin} (common-web, /api/admin/**). */
@RestController
@RequestMapping("/api/admin/configs")
@Tag(name = "admin-configs", description = "Business configs in Nacos (admin)")
public class AdminConfigController {

    private final ConfigService configs;

    public AdminConfigController(ConfigService configs) {
        this.configs = configs;
    }

    @GetMapping
    @Operation(summary = "The managed business configs")
    public List<ConfigSummary> list() {
        return configs.list();
    }

    @GetMapping("/{dataId}")
    @Operation(summary = "Content and md5 of a managed config; 403 CONFIG_NOT_MANAGED for any other Data ID")
    public ConfigResponse get(@PathVariable String dataId) {
        return configs.get(dataId);
    }

    @PutMapping("/{dataId}")
    @Operation(
            summary = "Replace a managed config (reason required, md5 of the content read; audited CONFIG_UPDATE)",
            description = "400 INVALID_YAML or VALIDATION_FAILED, 403 CONFIG_NOT_MANAGED, 409 CONFIG_CHANGED when the"
                    + " config changed since it was read, 503 CONFIG_SERVICE_UNAVAILABLE")
    public ConfigResponse update(@PathVariable String dataId, @Valid @RequestBody UpdateConfigRequest request) {
        return configs.update(dataId, request);
    }
}
