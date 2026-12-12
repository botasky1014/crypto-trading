package com.cryptotrading.account.service.impl;

import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verifyNoInteractions;

import com.cryptotrading.account.client.NacosConfigClient;
import com.cryptotrading.account.config.ConfigAdminProperties;
import com.cryptotrading.account.exception.AccountErrorCode;
import com.cryptotrading.account.model.dto.UpdateConfigRequest;
import com.cryptotrading.common.core.error.BusinessException;
import java.util.List;
import org.junit.jupiter.api.Test;

class ConfigServiceImplTest {

    final NacosConfigClient nacos = mock(NacosConfigClient.class);
    final ConfigAdminProperties properties = new ConfigAdminProperties();
    final ConfigServiceImpl service = new ConfigServiceImpl(nacos, properties);

    @Test
    void switchedOffTheApiAnswersUnavailableWithoutCallingNacos() {
        properties.setEnabled(false);
        properties.setManagedDataIds(List.of("risk.yaml"));

        assertUnavailable(() -> service.list());
        assertUnavailable(() -> service.get("risk.yaml"));
        assertUnavailable(() -> service.update("risk.yaml", new UpdateConfigRequest("a: 1", "test", null)));
        verifyNoInteractions(nacos);
    }

    private static void assertUnavailable(org.assertj.core.api.ThrowableAssert.ThrowingCallable call) {
        assertThatThrownBy(call)
                .isInstanceOfSatisfying(
                        BusinessException.class,
                        e -> org.assertj.core.api.Assertions.assertThat(e.getErrorCode())
                                .isEqualTo(AccountErrorCode.CONFIG_SERVICE_UNAVAILABLE));
    }
}
