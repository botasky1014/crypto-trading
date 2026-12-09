package com.cryptotrading.account.model.dto;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;
import org.jspecify.annotations.Nullable;

/**
 * New content of a managed config (P6-T05).
 *
 * @param content the whole YAML document; checked before it is written
 * @param reason why it is changed; required, kept in the audit record
 * @param md5 the md5 of the content this edit started from ({@code GET}); null to create a config that does not
 *     exist yet. A different current md5 is refused with CONFIG_CHANGED.
 */
public record UpdateConfigRequest(
        @NotNull @Size(max = 102_400) String content,
        @NotBlank @Size(max = 500) String reason,
        @Nullable @Size(max = 64) String md5) {}
