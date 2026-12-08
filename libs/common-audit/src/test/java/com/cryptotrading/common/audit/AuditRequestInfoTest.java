package com.cryptotrading.common.audit;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.web.context.request.RequestContextHolder;
import org.springframework.web.context.request.ServletRequestAttributes;

class AuditRequestInfoTest {

    @AfterEach
    void clear() {
        RequestContextHolder.resetRequestAttributes();
    }

    @Test
    void firstForwardedAddressIsTheClient() {
        MockHttpServletRequest request = new MockHttpServletRequest();
        request.setRemoteAddr("10.0.0.5");
        request.addHeader("X-Forwarded-For", "203.0.113.7, 10.0.0.2");
        request.addHeader("User-Agent", "Mozilla/5.0");
        request.addHeader("traceparent", "00-4bf92f3577b34da6a3ce929d0e0e4736-00f067aa0ba902b7-01");
        RequestContextHolder.setRequestAttributes(new ServletRequestAttributes(request));

        assertThat(AuditRequestInfo.current())
                .isEqualTo(new AuditRequestInfo("203.0.113.7", "Mozilla/5.0", "4bf92f3577b34da6a3ce929d0e0e4736"));
    }

    @Test
    void remoteAddressWithoutForwardedHeader() {
        MockHttpServletRequest request = new MockHttpServletRequest();
        request.setRemoteAddr("198.51.100.4");
        assertThat(AuditRequestInfo.of(request)).isEqualTo(new AuditRequestInfo("198.51.100.4", null, null));
    }

    @Test
    void nothingOutsideARequest() {
        assertThat(AuditRequestInfo.current()).isEqualTo(AuditRequestInfo.NONE);
    }
}
