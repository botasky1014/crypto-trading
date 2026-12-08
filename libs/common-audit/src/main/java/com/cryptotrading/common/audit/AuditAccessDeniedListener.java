package com.cryptotrading.common.audit;

import com.cryptotrading.common.core.error.CommonErrorCode;
import com.cryptotrading.common.web.security.AccessDeniedListener;
import jakarta.servlet.http.HttpServletRequest;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.security.access.AccessDeniedException;

/**
 * Records every 403 of the security filter chain (design.md 5.9.1: denied operations are audited too; user decision
 * 2026-12-08):
 * action {@code ACCESS_DENIED}, resource type {@code ENDPOINT}, resource id {@code "<METHOD> <path>"}, result {@code
 * DENIED}, error code {@code FORBIDDEN}, in a transaction of its own. 401 (no or invalid token) is not recorded.
 */
final class AuditAccessDeniedListener implements AccessDeniedListener {

    static final String ACTION = "ACCESS_DENIED";
    static final String RESOURCE_TYPE = "ENDPOINT";

    private static final Logger log = LoggerFactory.getLogger(AuditAccessDeniedListener.class);

    private final ObjectProvider<AuditRecorder> recorder;

    AuditAccessDeniedListener(ObjectProvider<AuditRecorder> recorder) {
        this.recorder = recorder;
    }

    @Override
    public void accessDenied(HttpServletRequest request, AccessDeniedException exception) {
        AuditRecorder auditRecorder = recorder.getObject();
        String endpoint = request.getMethod() + " " + request.getRequestURI();
        try {
            auditRecorder.writeSeparately(new AuditRecord(
                    ACTION,
                    RESOURCE_TYPE,
                    endpoint,
                    AuditActor.current(auditRecorder.application()),
                    null,
                    AuditRequestInfo.of(request),
                    AuditResult.DENIED,
                    CommonErrorCode.FORBIDDEN.code(),
                    null,
                    null,
                    null));
        } catch (RuntimeException e) {
            log.error("Could not record the denied request {}", endpoint, e);
        }
    }
}
