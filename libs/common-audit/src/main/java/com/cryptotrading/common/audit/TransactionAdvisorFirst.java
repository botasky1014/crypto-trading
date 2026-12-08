package com.cryptotrading.common.audit;

import org.springframework.beans.factory.config.BeanPostProcessor;
import org.springframework.core.Ordered;
import org.springframework.core.PriorityOrdered;
import org.springframework.transaction.interceptor.BeanFactoryTransactionAttributeSourceAdvisor;

/**
 * Moves the {@code @Transactional} advisor one step ahead of the {@link Audited} advisor, so the audit advice runs
 * inside the business transaction. Both have the lowest precedence by default, where Spring does not define their
 * order. Only an advisor still at the default is changed. {@link PriorityOrdered}: registered before the auto-proxy
 * creator, which creates the advisors.
 */
final class TransactionAdvisorFirst implements BeanPostProcessor, PriorityOrdered {

    @Override
    public Object postProcessAfterInitialization(Object bean, String beanName) {
        if (bean instanceof BeanFactoryTransactionAttributeSourceAdvisor advisor
                && advisor.getOrder() == Ordered.LOWEST_PRECEDENCE) {
            advisor.setOrder(Ordered.LOWEST_PRECEDENCE - 1);
        }
        return bean;
    }

    @Override
    public int getOrder() {
        return Ordered.LOWEST_PRECEDENCE;
    }
}
