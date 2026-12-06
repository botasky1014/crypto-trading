package com.cryptotrading.marketdata.listener;

import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;

import com.cryptotrading.marketdata.service.AssetService;
import java.nio.charset.StandardCharsets;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.springframework.data.redis.connection.DefaultMessage;

class AssetInvalidationListenerTest {

    @Test
    void evictsEverySymbolOfTheMessage() {
        AssetService service = mock(AssetService.class);

        new AssetInvalidationListener(service)
                .onMessage(
                        new DefaultMessage(
                                "md:assets:invalidate".getBytes(StandardCharsets.UTF_8),
                                "BTC/USD, ETH/USD,,".getBytes(StandardCharsets.UTF_8)),
                        null);

        verify(service).evictLocal(List.of("BTC/USD", "ETH/USD"));
    }
}
