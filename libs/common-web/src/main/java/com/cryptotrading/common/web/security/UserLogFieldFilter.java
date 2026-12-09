package com.cryptotrading.common.web.security;

import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import org.jspecify.annotations.Nullable;
import org.slf4j.MDC;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.GrantedAuthority;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.oauth2.server.resource.authentication.JwtAuthenticationToken;
import org.springframework.web.filter.OncePerRequestFilter;

/**
 * Puts the user of an authenticated request into the MDC as {@code user.id} (the token's {@code sub}, design.md
 * 9.5; same key as common-observability's {@code LogFields.USER_ID}), so every log line of the request carries
 * {@code "user":{"id":...}}. Service client tokens ({@code internal.*} scopes) are not users: the user an internal
 * call is about is in its path, not in the token. Runs right after the bearer token was authenticated.
 */
class UserLogFieldFilter extends OncePerRequestFilter {

    static final String USER_ID = "user.id";

    private static final String INTERNAL_SCOPE_PREFIX = "SCOPE_internal.";

    @Override
    protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response, FilterChain chain)
            throws ServletException, IOException {
        String userId = userId(SecurityContextHolder.getContext().getAuthentication());
        if (userId == null) {
            chain.doFilter(request, response);
            return;
        }
        try (MDC.MDCCloseable ignored = MDC.putCloseable(USER_ID, userId)) {
            chain.doFilter(request, response);
        }
    }

    static @Nullable String userId(@Nullable Authentication authentication) {
        if (!(authentication instanceof JwtAuthenticationToken token) || !token.isAuthenticated()) {
            return null;
        }
        boolean serviceClient = token.getAuthorities().stream()
                .map(GrantedAuthority::getAuthority)
                .anyMatch(a -> a.startsWith(INTERNAL_SCOPE_PREFIX));
        String subject = token.getToken().getSubject();
        return serviceClient || subject == null || subject.isBlank() ? null : subject;
    }
}
