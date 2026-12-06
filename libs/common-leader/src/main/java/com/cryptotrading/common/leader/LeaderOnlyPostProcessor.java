package com.cryptotrading.common.leader;

import org.springframework.aop.Pointcut;
import org.springframework.aop.framework.autoproxy.AbstractBeanFactoryAwareAdvisingPostProcessor;
import org.springframework.aop.support.ComposablePointcut;
import org.springframework.aop.support.DefaultPointcutAdvisor;
import org.springframework.aop.support.annotation.AnnotationMatchingPointcut;
import org.springframework.beans.factory.ObjectProvider;

/**
 * Proxies beans that use {@link LeaderOnly} (same mechanism as {@code @Async}; no AspectJ). Class proxies, so
 * annotated classes need no interface.
 */
class LeaderOnlyPostProcessor extends AbstractBeanFactoryAwareAdvisingPostProcessor {

    LeaderOnlyPostProcessor(ObjectProvider<LeaderState> state) {
        Pointcut pointcut = new ComposablePointcut(new AnnotationMatchingPointcut(LeaderOnly.class, true))
                .union(new AnnotationMatchingPointcut(null, LeaderOnly.class, true));
        this.advisor = new DefaultPointcutAdvisor(pointcut, new LeaderOnlyInterceptor(state));
        setBeforeExistingAdvisors(true);
        setProxyTargetClass(true);
    }
}
