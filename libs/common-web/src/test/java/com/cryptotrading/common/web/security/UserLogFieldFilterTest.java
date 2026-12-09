package com.cryptotrading.common.web.security;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Instant;
import java.util.List;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.slf4j.MDC;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.security.oauth2.server.resource.authentication.JwtAuthenticationToken;

class UserLogFieldFilterTest {

    @AfterEach
    void clear() {
        SecurityContextHolder.clearContext();
        MDC.clear();
    }

    @Test
    void userTokenSetsUserIdForTheRequestOnly() throws Exception {
        authenticate("user-1", "ROLE_USER");

        assertThat(userIdSeenByTheRequest()).isEqualTo("user-1");
        assertThat(MDC.get(UserLogFieldFilter.USER_ID)).isNull();
    }

    @Test
    void serviceClientsAndAnonymousRequestsHaveNoUserId() throws Exception {
        assertThat(userIdSeenByTheRequest()).isNull();

        authenticate("service-account-svc-order", "SCOPE_internal.ledger");
        assertThat(userIdSeenByTheRequest()).isNull();
    }

    private static void authenticate(String subject, String authority) {
        Jwt jwt = Jwt.withTokenValue("token")
                .header("alg", "none")
                .subject(subject)
                .issuedAt(Instant.now())
                .build();
        SecurityContextHolder.getContext()
                .setAuthentication(new JwtAuthenticationToken(jwt, List.of(new SimpleGrantedAuthority(authority))));
    }

    private static String userIdSeenByTheRequest() throws Exception {
        AtomicReference<String> seen = new AtomicReference<>();
        new UserLogFieldFilter()
                .doFilter(
                        new MockHttpServletRequest("GET", "/api/me"),
                        new MockHttpServletResponse(),
                        (request, response) -> seen.set(MDC.get(UserLogFieldFilter.USER_ID)));
        return seen.get();
    }
}
