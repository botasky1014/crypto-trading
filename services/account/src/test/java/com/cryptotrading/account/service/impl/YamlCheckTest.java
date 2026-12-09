package com.cryptotrading.account.service.impl;

import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.cryptotrading.account.exception.AccountErrorCode;
import com.cryptotrading.common.core.error.BusinessException;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

class YamlCheckTest {

    @ParameterizedTest
    @ValueSource(strings = {"risk:\n  max-orders-per-minute: 5\n", "# only a comment\n", "", "a: 1\n---\nb: 2\n"})
    void mappingsAndEmptyDocumentsAreValid(String content) {
        assertThatCode(() -> YamlCheck.requireValid(content)).doesNotThrowAnyException();
    }

    @ParameterizedTest
    @ValueSource(
            strings = {
                "risk:\n  max-orders-per-minute: [5\n",
                "risk:\n\tmax: 1\n",
                "a: 1\na: 2\n",
                "just a string\n",
                "- a\n- b\n",
                "a: !!javax.script.ScriptEngineManager [x]\n"
            })
    void brokenOrNonMappingYamlIsRefused(String content) {
        assertThatThrownBy(() -> YamlCheck.requireValid(content))
                .isInstanceOfSatisfying(
                        BusinessException.class,
                        e -> org.assertj.core.api.Assertions.assertThat(e.getErrorCode())
                                .isEqualTo(AccountErrorCode.INVALID_YAML));
    }
}
