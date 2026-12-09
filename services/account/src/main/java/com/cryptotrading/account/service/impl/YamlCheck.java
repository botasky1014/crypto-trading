package com.cryptotrading.account.service.impl;

import com.cryptotrading.account.exception.AccountErrorCode;
import com.cryptotrading.common.core.error.BusinessException;
import java.util.Map;
import org.yaml.snakeyaml.LoaderOptions;
import org.yaml.snakeyaml.Yaml;
import org.yaml.snakeyaml.constructor.SafeConstructor;
import org.yaml.snakeyaml.error.YAMLException;

/**
 * Syntax check of a config before it is written (P6-T05): valid YAML whose documents are mappings (or empty), which
 * is what Spring can bind. Safe constructor only: no custom tags, so no object of any class is created.
 */
final class YamlCheck {

    private YamlCheck() {}

    static void requireValid(String content) {
        LoaderOptions options = new LoaderOptions();
        options.setAllowDuplicateKeys(false);
        try {
            for (Object document : new Yaml(new SafeConstructor(options)).loadAll(content)) {
                if (document != null && !(document instanceof Map)) {
                    throw invalid("a document is a " + document.getClass().getSimpleName() + ", not a mapping");
                }
            }
        } catch (YAMLException e) {
            // The parser's message names line and column; it quotes no more than the offending token.
            throw invalid(String.valueOf(e.getMessage()));
        }
    }

    private static BusinessException invalid(String detail) {
        return new BusinessException(AccountErrorCode.INVALID_YAML, "Invalid YAML: " + detail);
    }
}
