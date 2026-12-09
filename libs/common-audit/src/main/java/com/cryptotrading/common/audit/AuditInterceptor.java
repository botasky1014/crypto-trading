package com.cryptotrading.common.audit;

import com.cryptotrading.common.core.error.BusinessException;
import com.cryptotrading.common.core.error.CommonErrorCode;
import java.lang.reflect.Method;
import org.aopalliance.intercept.MethodInterceptor;
import org.aopalliance.intercept.MethodInvocation;
import org.jspecify.annotations.Nullable;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.aop.support.AopUtils;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.core.annotation.AnnotatedElementUtils;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.transaction.support.TransactionSynchronizationManager;

/**
 * The advice behind {@link Audited} (design.md 5.9.3). Runs inside the business transaction: the transaction
 * advisor is ordered before it ({@link AuditAutoConfiguration}), and a call without a transaction fails.
 *
 * <p>Its collaborators are looked up on first use: advisors are created while the context is still setting up
 * its post-processors, and the outbox, MyBatis and Jackson beans should not be created that early.
 */
final class AuditInterceptor implements MethodInterceptor {

    private static final Logger log = LoggerFactory.getLogger(AuditInterceptor.class);

    /** Resource id of a failure record whose id could not be determined. */
    static final String UNKNOWN_RESOURCE = "-";

    /** Error code of a {@link Audited#failedWhen()} failure without {@link Audited#errorCode()}. */
    static final String FAILED = "FAILED";

    private final ObjectProvider<AuditRecorder> recorder;
    private final ObjectProvider<AuditSnapshots> snapshots;
    private final AuditExpressions expressions = new AuditExpressions();

    AuditInterceptor(ObjectProvider<AuditRecorder> recorder, ObjectProvider<AuditSnapshots> snapshots) {
        this.recorder = recorder;
        this.snapshots = snapshots;
    }

    @Override
    public @Nullable Object invoke(MethodInvocation invocation) throws Throwable {
        Object target = invocation.getThis();
        Method method = target == null
                ? invocation.getMethod()
                : AopUtils.getMostSpecificMethod(invocation.getMethod(), AopUtils.getTargetClass(target));
        Audited audited = AnnotatedElementUtils.findMergedAnnotation(method, Audited.class);
        if (audited == null) {
            return invocation.proceed();
        }
        if (!TransactionSynchronizationManager.isActualTransactionActive()) {
            throw new IllegalStateException(
                    "@Audited method " + method.getDeclaringClass().getName() + "." + method.getName()
                            + " must run in a transaction (@Transactional in service.impl)");
        }
        AuditRecorder auditRecorder = recorder.getObject();
        AuditSnapshots auditSnapshots = snapshots.getObject();
        @Nullable Object[] args = invocation.getArguments();
        AuditActor actor = AuditActor.current(auditRecorder.application());
        AuditRequestInfo request = AuditRequestInfo.current();

        String idBefore = expressions.textOrNull(audited.resourceId(), method, args, null);
        String before = auditSnapshots.snapshot(audited.resourceType(), idBefore);

        Object result;
        try {
            result = invocation.proceed();
        } catch (Throwable error) {
            recordFailure(auditRecorder, audited, method, args, actor, request, before, idBefore, error);
            throw error;
        }

        String resourceId = expressions.text(audited.resourceId(), method, args, result);
        if (resourceId == null) {
            throw new IllegalStateException("@Audited resourceId '" + audited.resourceId() + "' of "
                    + method.getDeclaringClass().getName() + "." + method.getName() + " is null after the call");
        }
        String after = auditSnapshots.snapshot(audited.resourceType(), resourceId);
        boolean failed = expressions.test(audited.failedWhen(), method, args, result);
        String failureCode = null;
        if (failed) {
            failureCode = expressions.text(audited.errorCode(), method, args, result);
            if (failureCode == null) {
                failureCode = FAILED;
            }
        }
        auditRecorder.write(new AuditRecord(
                audited.action(),
                audited.resourceType(),
                resourceId,
                actor,
                onBehalfOf(audited, method, args, result, false),
                request,
                failed ? AuditResult.FAILURE : AuditResult.SUCCESS,
                failureCode,
                before,
                after,
                expressions.text(audited.reason(), method, args, result)));
        return result;
    }

    private void recordFailure(
            AuditRecorder auditRecorder,
            Audited audited,
            Method method,
            @Nullable Object[] args,
            AuditActor actor,
            AuditRequestInfo request,
            @Nullable String before,
            @Nullable String idBefore,
            Throwable error) {
        try {
            boolean denied = isDenied(error);
            AuditRecord record = new AuditRecord(
                    audited.action(),
                    audited.resourceType(),
                    idBefore == null ? UNKNOWN_RESOURCE : idBefore,
                    actor,
                    onBehalfOf(audited, method, args, null, true),
                    request,
                    denied ? AuditResult.DENIED : AuditResult.FAILURE,
                    errorCode(error, denied),
                    before,
                    null,
                    expressions.textOrNull(audited.reason(), method, args, null));
            if (!PendingFailures.defer(record)) {
                auditRecorder.writeSeparately(record);
            }
        } catch (RuntimeException | Error recordError) {
            // The business error is what the caller must see; the lost record is logged loudly.
            log.error(
                    "Could not record the {} audit event of {} {} after: {}",
                    audited.action(),
                    audited.resourceType(),
                    idBefore,
                    error.toString(),
                    recordError);
            error.addSuppressed(recordError);
        }
    }

    private @Nullable String onBehalfOf(
            Audited audited, Method method, @Nullable Object[] args, @Nullable Object result, boolean lenient) {
        String fromAnnotation = lenient
                ? expressions.textOrNull(audited.onBehalfOf(), method, args, result)
                : expressions.text(audited.onBehalfOf(), method, args, result);
        return fromAnnotation != null
                ? fromAnnotation
                : AuditContext.onBehalfOf().orElse(null);
    }

    static boolean isDenied(Throwable error) {
        return error instanceof AccessDeniedException
                || (error instanceof BusinessException business
                        && business.getErrorCode().httpStatus() == CommonErrorCode.FORBIDDEN.httpStatus());
    }

    static String errorCode(Throwable error, boolean denied) {
        if (error instanceof BusinessException business) {
            return business.getErrorCode().code();
        }
        return denied ? CommonErrorCode.FORBIDDEN.code() : CommonErrorCode.INTERNAL_ERROR.code();
    }
}
