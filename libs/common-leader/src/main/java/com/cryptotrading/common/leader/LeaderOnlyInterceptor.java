package com.cryptotrading.common.leader;

import org.aopalliance.intercept.MethodInterceptor;
import org.aopalliance.intercept.MethodInvocation;
import org.jspecify.annotations.Nullable;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.ObjectProvider;

/** Skips {@link LeaderOnly} methods when this instance is not leader. */
class LeaderOnlyInterceptor implements MethodInterceptor {

    private static final Logger log = LoggerFactory.getLogger(LeaderOnlyInterceptor.class);

    private final ObjectProvider<LeaderState> state;

    /** The state is looked up per call, so the post-processor does not create it early. */
    LeaderOnlyInterceptor(ObjectProvider<LeaderState> state) {
        this.state = state;
    }

    @Override
    public @Nullable Object invoke(MethodInvocation invocation) throws Throwable {
        LeaderState current = state.getIfAvailable();
        if (current != null && current.isLeader()) {
            return invocation.proceed();
        }
        if (invocation.getMethod().getReturnType() != void.class) {
            throw new IllegalStateException("@LeaderOnly method " + invocation.getMethod()
                    + " was skipped (not leader) but has a return value; use it on void methods only");
        }
        log.debug("Skipping {}: not leader", invocation.getMethod().getName());
        return null;
    }
}
