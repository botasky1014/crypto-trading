package com.cryptotrading.common.audit;

import jakarta.servlet.http.HttpServletRequest;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.jspecify.annotations.Nullable;
import org.slf4j.MDC;
import org.springframework.util.ClassUtils;
import org.springframework.web.context.request.RequestAttributes;
import org.springframework.web.context.request.RequestContextHolder;
import org.springframework.web.context.request.ServletRequestAttributes;

/**
 * Request context of an audit record (design.md 5.9.2): client IP (first {@code X-Forwarded-For} value, which the
 * gateway passes on; the remote address otherwise), {@code User-Agent}, and the trace id (MDC {@code traceId} as set
 * by Micrometer Tracing, otherwise the W3C {@code traceparent} header). All null outside a request.
 */
record AuditRequestInfo(
        @Nullable String clientIp,
        @Nullable String userAgent,
        @Nullable String traceId) {

    static final AuditRequestInfo NONE = new AuditRequestInfo(null, null, null);

    static final int MAX_USER_AGENT = 512;

    private static final boolean SERVLET =
            ClassUtils.isPresent("jakarta.servlet.http.HttpServletRequest", AuditRequestInfo.class.getClassLoader());

    private static final Pattern TRACEPARENT = Pattern.compile("^[0-9a-f]{2}-([0-9a-f]{32})-[0-9a-f]{16}-[0-9a-f]{2}$");
    private static final String INVALID_TRACE_ID = "0".repeat(32);

    /** The current request's context, or only the trace id when there is no request. */
    static AuditRequestInfo current() {
        if (SERVLET) {
            RequestAttributes attributes = RequestContextHolder.getRequestAttributes();
            if (attributes instanceof ServletRequestAttributes servlet) {
                return of(servlet.getRequest());
            }
        }
        return new AuditRequestInfo(null, null, mdcTraceId());
    }

    static AuditRequestInfo of(HttpServletRequest request) {
        return new AuditRequestInfo(clientIp(request), userAgent(request), traceId(request));
    }

    static @Nullable String clientIp(HttpServletRequest request) {
        String forwarded = request.getHeader("X-Forwarded-For");
        if (forwarded != null) {
            String first = forwarded.split(",", 2)[0].trim();
            if (!first.isEmpty()) {
                return first;
            }
        }
        String remote = request.getRemoteAddr();
        return remote == null || remote.isBlank() ? null : remote;
    }

    private static @Nullable String userAgent(HttpServletRequest request) {
        String agent = request.getHeader("User-Agent");
        if (agent == null || agent.isBlank()) {
            return null;
        }
        return agent.length() > MAX_USER_AGENT ? agent.substring(0, MAX_USER_AGENT) : agent;
    }

    private static @Nullable String traceId(HttpServletRequest request) {
        String fromMdc = mdcTraceId();
        if (fromMdc != null) {
            return fromMdc;
        }
        String header = request.getHeader("traceparent");
        if (header != null) {
            Matcher m = TRACEPARENT.matcher(header.trim());
            if (m.matches() && !m.group(1).equals(INVALID_TRACE_ID)) {
                return m.group(1);
            }
        }
        return null;
    }

    private static @Nullable String mdcTraceId() {
        String traceId = MDC.get("traceId");
        return traceId == null || traceId.isBlank() ? null : traceId;
    }
}
