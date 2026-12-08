package com.cryptotrading.common.web.security;

import jakarta.servlet.http.HttpServletRequest;
import org.springframework.security.access.AccessDeniedException;

/**
 * Told about every request the security filter chain rejects with 403 (an authenticated caller without the role or
 * scope the path needs), before the Problem Details response is written. Beans of this type are picked up by the
 * default security setup; common-audit uses it to record {@code DENIED} audit events (P6-T02).
 *
 * <p>Runs on the request thread: return quickly. Exceptions are logged and do not change the response.
 */
@FunctionalInterface
public interface AccessDeniedListener {

    void accessDenied(HttpServletRequest request, AccessDeniedException exception);
}
