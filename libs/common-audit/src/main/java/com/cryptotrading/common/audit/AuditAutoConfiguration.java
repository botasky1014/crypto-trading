package com.cryptotrading.common.audit;

import com.cryptotrading.common.kafka.outbox.EventOutbox;
import com.cryptotrading.common.kafka.outbox.OutboxDispatcher;
import com.cryptotrading.common.kafka.outbox.OutboxFactory;
import com.cryptotrading.common.mybatis.outbox.OutboxStore;
import java.time.Clock;
import org.mybatis.spring.SqlSessionTemplate;
import org.springframework.aop.Advisor;
import org.springframework.aop.support.DefaultPointcutAdvisor;
import org.springframework.aop.support.annotation.AnnotationMatchingPointcut;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.config.BeanDefinition;
import org.springframework.boot.autoconfigure.AutoConfiguration;
import org.springframework.boot.autoconfigure.condition.ConditionalOnBean;
import org.springframework.boot.autoconfigure.condition.ConditionalOnClass;
import org.springframework.boot.autoconfigure.condition.ConditionalOnWebApplication;
import org.springframework.boot.transaction.autoconfigure.TransactionAutoConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Role;
import org.springframework.core.Ordered;
import org.springframework.core.env.Environment;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.TransactionTemplate;
import tools.jackson.databind.json.JsonMapper;

/**
 * common-audit (design.md 5.9.3, P6-T02) for services with common-mybatis and common-kafka: the {@link Audited}
 * advice, {@link AuditSnapshotProvider} lookup, the {@code DENIED} records of the security filter chain, and the
 * outbox pair for table {@code audit_outbox} (publishing and delivery to {@code audit.events}, built by common-kafka's
 * {@link OutboxFactory} with the same settings as {@code outbox}). The dispatcher only starts when the service has the
 * table (SQL in {@code db/fragments/audit_outbox.sql} of this library).
 *
 * <p>Order of the advice: {@code @Transactional} must be the outer advice so that the record is written in the
 * business transaction. Both advisors have the lowest precedence by default, where their order is not defined, so
 * the transaction advisor is moved one step ahead ({@link TransactionAdvisorFirst}). A third advice, outside the
 * transaction, writes the FAILURE / DENIED records of a call that started its own transaction after that transaction
 * ended ({@link PendingFailures}).
 */
@AutoConfiguration(
        after = TransactionAutoConfiguration.class,
        afterName = "com.cryptotrading.common.kafka.outbox.OutboxKafkaAutoConfiguration")
@ConditionalOnBean({OutboxFactory.class, SqlSessionTemplate.class, PlatformTransactionManager.class})
public class AuditAutoConfiguration {

    /** Table of the audit outbox. */
    public static final String TABLE = "audit_outbox";

    /** The audit outbox's store and publisher; not exposed as {@link OutboxStore} / {@link EventOutbox} beans. */
    record AuditOutbox(OutboxStore store, EventOutbox events) {}

    @Bean
    AuditOutbox auditOutbox(SqlSessionTemplate sqlSessionTemplate, OutboxFactory factory) {
        OutboxStore store = new OutboxStore(sqlSessionTemplate, TABLE);
        return new AuditOutbox(store, factory.eventOutbox(store));
    }

    /** Not an autowire candidate: injection of the service's own {@code OutboxDispatcher} stays unambiguous. */
    @Bean(autowireCandidate = false)
    OutboxDispatcher auditOutboxDispatcher(AuditOutbox auditOutbox, OutboxFactory factory) {
        return factory.dispatcher(auditOutbox.store());
    }

    @Bean
    AuditRecorder auditRecorder(
            AuditOutbox auditOutbox, PlatformTransactionManager transactionManager, Environment environment) {
        TransactionTemplate separate = new TransactionTemplate(transactionManager);
        separate.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRES_NEW);
        String application = environment.getProperty("spring.application.name", "unknown");
        return new AuditRecorder(auditOutbox.events(), separate, application, Clock.systemUTC());
    }

    @Bean
    AuditSnapshots auditSnapshots(
            ObjectProvider<AuditSnapshotProvider> providers, ObjectProvider<JsonMapper> jsonMapper) {
        JsonMapper base = jsonMapper.getIfAvailable(() -> JsonMapper.builder().build());
        return new AuditSnapshots(providers.orderedStream().toList(), new AuditJson(base));
    }

    @Bean
    @Role(BeanDefinition.ROLE_INFRASTRUCTURE)
    static Advisor auditedAdvisor(ObjectProvider<AuditRecorder> recorder, ObjectProvider<AuditSnapshots> snapshots) {
        DefaultPointcutAdvisor advisor = new DefaultPointcutAdvisor(
                AnnotationMatchingPointcut.forMethodAnnotation(Audited.class),
                new AuditInterceptor(recorder, snapshots));
        advisor.setOrder(Ordered.LOWEST_PRECEDENCE);
        return advisor;
    }

    /** Outside the transaction advice: failure records of a call that started the transaction come after it. */
    @Bean
    @Role(BeanDefinition.ROLE_INFRASTRUCTURE)
    static Advisor auditedFailuresAdvisor(ObjectProvider<AuditRecorder> recorder) {
        DefaultPointcutAdvisor advisor = new DefaultPointcutAdvisor(
                AnnotationMatchingPointcut.forMethodAnnotation(Audited.class), new PendingFailures(recorder));
        advisor.setOrder(Ordered.HIGHEST_PRECEDENCE);
        return advisor;
    }

    @Bean
    @Role(BeanDefinition.ROLE_INFRASTRUCTURE)
    static TransactionAdvisorFirst transactionAdvisorFirst() {
        return new TransactionAdvisorFirst();
    }

    @Configuration(proxyBeanMethods = false)
    @ConditionalOnWebApplication(type = ConditionalOnWebApplication.Type.SERVLET)
    @ConditionalOnClass(name = "com.cryptotrading.common.web.security.AccessDeniedListener")
    static class DeniedConfiguration {

        @Bean
        AuditAccessDeniedListener auditAccessDeniedListener(ObjectProvider<AuditRecorder> recorder) {
            return new AuditAccessDeniedListener(recorder);
        }
    }
}
