package com.cryptotrading.order.client;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.BDDMockito.given;
import static org.mockito.BDDMockito.willThrow;
import static org.mockito.Mockito.mock;

import com.cryptotrading.api.ledger.LedgerInternalApi;
import com.cryptotrading.common.web.client.InternalHttpClients;
import com.cryptotrading.order.model.dto.FreezeAmount;
import com.cryptotrading.order.model.dto.FreezeResult;
import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.web.client.HttpClientErrorException;
import org.springframework.web.client.ResourceAccessException;

/** The client never throws: failures become UNKNOWN (freeze) or "not released" (release). */
class LedgerClientTest {

    final LedgerInternalApi api = mock(LedgerInternalApi.class);
    final LedgerClient client;

    LedgerClientTest() {
        InternalHttpClients clients = mock(InternalHttpClients.class);
        given(clients.create(LedgerInternalApi.class, LedgerInternalApi.SERVICE))
                .willReturn(api);
        client = new LedgerClient(clients);
    }

    static final FreezeAmount AMOUNT = new FreezeAmount("USD", new BigDecimal("43.1075"));

    @Test
    void noLedgerInstanceMakesTheFreezeUnknownAndTheReleaseFail() {
        // What Spring Cloud LoadBalancer throws while ledger is not registered.
        IllegalStateException noInstance = new IllegalStateException("No instances available for ledger");
        given(api.freeze(any())).willThrow(noInstance);
        willThrow(noInstance).given(api).release(anyLong());

        assertThat(client.freeze(1, "alice", AMOUNT).outcome()).isEqualTo(FreezeResult.Outcome.UNKNOWN);
        assertThat(client.release(1)).isFalse();
    }

    @Test
    void anUnreachableLedgerMakesTheFreezeUnknown() {
        given(api.freeze(any())).willThrow(new ResourceAccessException("Connection refused"));

        assertThat(client.freeze(1, "alice", AMOUNT).outcome()).isEqualTo(FreezeResult.Outcome.UNKNOWN);
    }

    @Test
    void aRefusalIsRefusedAndAMissingFreezeCountsAsReleased() {
        given(api.freeze(any()))
                .willThrow(HttpClientErrorException.create(
                        HttpStatus.CONFLICT,
                        "Conflict",
                        HttpHeaders.EMPTY,
                        "{\"code\":\"INSUFFICIENT_BALANCE\"}".getBytes(StandardCharsets.UTF_8),
                        StandardCharsets.UTF_8));
        willThrow(HttpClientErrorException.create(
                        HttpStatus.NOT_FOUND, "Not Found", HttpHeaders.EMPTY, new byte[0], StandardCharsets.UTF_8))
                .given(api)
                .release(2);

        FreezeResult refused = client.freeze(2, "alice", AMOUNT);
        assertThat(refused.outcome()).isEqualTo(FreezeResult.Outcome.REFUSED);
        // Built here without RestClient's body converters, the code falls back to the status.
        assertThat(refused.code()).isEqualTo("HTTP_409");
        assertThat(client.release(2)).isTrue();
    }
}
