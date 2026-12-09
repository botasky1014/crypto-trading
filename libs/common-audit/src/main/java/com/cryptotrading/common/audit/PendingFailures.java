package com.cryptotrading.common.audit;

import java.util.ArrayList;
import java.util.List;
import org.aopalliance.intercept.MethodInterceptor;
import org.aopalliance.intercept.MethodInvocation;
import org.jspecify.annotations.Nullable;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.transaction.support.TransactionSynchronizationManager;

/**
 * Writes FAILURE / DENIED records after the business transaction has ended (P6-T04). The outer advice of an
 * {@link Audited} method that is called without a transaction (it starts its own): the failure records of the call
 * are collected here and written once the transaction advice has rolled back and returned the connection. Writing
 * them in a new transaction while the business transaction still holds its connection needs a second connection per
 * thread, and enough concurrent failures (e.g. 50 refused freezes) exhaust the pool and wait for each other.
 *
 * <p>An audited method called inside a transaction someone else started writes its failure record in a transaction
 * of its own right away ({@link AuditRecorder#writeSeparately}).
 */
final class PendingFailures implements MethodInterceptor {

    private static final Logger log = LoggerFactory.getLogger(PendingFailures.class);

    private static final ThreadLocal<@Nullable List<AuditRecord>> PENDING = new ThreadLocal<>();

    private final ObjectProvider<AuditRecorder> recorder;

    PendingFailures(ObjectProvider<AuditRecorder> recorder) {
        this.recorder = recorder;
    }

    /**
     * Keeps the record for the outermost audited call of this thread.
     *
     * @return false when no audited call without a transaction is running: write it now
     */
    static boolean defer(AuditRecord record) {
        List<AuditRecord> pending = PENDING.get();
        if (pending == null) {
            return false;
        }
        pending.add(record);
        return true;
    }

    @Override
    public @Nullable Object invoke(MethodInvocation invocation) throws Throwable {
        if (PENDING.get() != null || TransactionSynchronizationManager.isActualTransactionActive()) {
            return invocation.proceed();
        }
        List<AuditRecord> pending = new ArrayList<>();
        PENDING.set(pending);
        Object result;
        try {
            result = invocation.proceed();
        } catch (Throwable error) {
            PENDING.remove();
            write(pending, error);
            throw error;
        }
        PENDING.remove();
        write(pending, null);
        return result;
    }

    private void write(List<AuditRecord> pending, @Nullable Throwable error) {
        for (AuditRecord record : pending) {
            try {
                recorder.getObject().writeSeparately(record);
            } catch (RuntimeException | Error recordError) {
                // The business outcome is what the caller must see; the lost record is logged loudly.
                log.error(
                        "Could not record the {} audit event of {} {}",
                        record.action(),
                        record.resourceType(),
                        record.resourceId(),
                        recordError);
                if (error != null) {
                    error.addSuppressed(recordError);
                }
            }
        }
    }
}
