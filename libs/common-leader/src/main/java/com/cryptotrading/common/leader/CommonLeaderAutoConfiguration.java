package com.cryptotrading.common.leader;

import io.micrometer.core.instrument.MeterRegistry;
import java.time.Clock;
import javax.sql.DataSource;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.boot.autoconfigure.AutoConfiguration;
import org.springframework.boot.autoconfigure.condition.ConditionalOnBean;
import org.springframework.boot.autoconfigure.condition.ConditionalOnClass;
import org.springframework.boot.autoconfigure.condition.ConditionalOnMissingBean;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.env.Environment;
import org.springframework.integration.jdbc.lock.DefaultLockRepository;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.PlatformTransactionManager;

/**
 * Leader election of a service (design.md 5.2.2). {@link LeaderState} and {@link LeaderOnly} are always
 * available; the election itself runs when the service has a DataSource and {@code
 * crypto-trading.leader.enabled} is not false (otherwise the instance is never leader).
 *
 * <p>Two ways to elect, both with the fencing epoch of table {@code leader_epoch}: the JDBC lock (default, {@link
 * LeaderElection}) or, in the {@code k8s-native} experiment (P9-T08), a Kubernetes Lease held by Spring Cloud
 * Kubernetes ({@link LeaseLeaderElection}), chosen by its own switch {@value #LEASE_ELECTION_PROPERTY}.
 */
@AutoConfiguration(
        afterName = {
            "org.springframework.boot.jdbc.autoconfigure.DataSourceAutoConfiguration",
            "org.springframework.boot.jdbc.autoconfigure.DataSourceTransactionManagerAutoConfiguration",
            "org.springframework.boot.jdbc.autoconfigure.JdbcTemplateAutoConfiguration"
        })
@EnableConfigurationProperties(LeaderProperties.class)
public class CommonLeaderAutoConfiguration {

    static final String LOCK_REGION = "LEADER";

    /** Spring Cloud Kubernetes' switch for its Lease election; true replaces the JDBC lock. */
    static final String LEASE_ELECTION_PROPERTY = "spring.cloud.kubernetes.leader.election.enabled";

    @Bean
    @ConditionalOnMissingBean
    LeaderState leaderState(LeaderProperties properties, Environment environment) {
        String role = properties.role();
        return new LeaderState(role != null ? role : environment.getRequiredProperty("spring.application.name"));
    }

    @Bean
    static LeaderOnlyPostProcessor leaderOnlyPostProcessor(ObjectProvider<LeaderState> state) {
        return new LeaderOnlyPostProcessor(state);
    }

    @Configuration(proxyBeanMethods = false)
    @ConditionalOnBean({DataSource.class, PlatformTransactionManager.class})
    @ConditionalOnProperty(prefix = LeaderProperties.PREFIX, name = "enabled", matchIfMissing = true)
    static class EpochConfiguration {

        // One of the two elections below; both begin and end terms through LeaderTerms.

        @Bean
        LeaderIdentity leaderIdentity() {
            return LeaderIdentity.create();
        }

        @Bean
        LeaderEpochRepository leaderEpochRepository(
                DataSource dataSource, PlatformTransactionManager transactionManager, ObjectProvider<Clock> clock) {
            return new LeaderEpochRepository(
                    new JdbcTemplate(dataSource), transactionManager, clock.getIfAvailable(Clock::systemUTC));
        }

        @Bean
        LeaderTerms leaderTerms(
                LeaderIdentity identity,
                LeaderState state,
                LeaderEpochRepository epochs,
                ApplicationEventPublisher publisher) {
            return new LeaderTerms(identity, state, epochs, publisher);
        }

        @Configuration(proxyBeanMethods = false)
        @ConditionalOnProperty(name = LEASE_ELECTION_PROPERTY, havingValue = "false", matchIfMissing = true)
        static class ElectionConfiguration {

            /**
             * JDBC lock store (table INT_LOCK, region {@value #LOCK_REGION}). A bean, because it takes the transaction
             * manager from the context and checks at startup that the table exists.
             */
            @Bean
            DefaultLockRepository leaderLockRepository(DataSource dataSource, LeaderIdentity identity) {
                DefaultLockRepository repository = new DefaultLockRepository(dataSource, identity.clientId());
                repository.setRegion(LOCK_REGION);
                return repository;
            }

            @Bean
            LeaderElection leaderElection(
                    LeaderIdentity identity,
                    LeaderTerms terms,
                    DefaultLockRepository leaderLockRepository,
                    LeaderProperties properties) {
                return new LeaderElection(new EpochCandidate(identity, terms), leaderLockRepository, properties);
            }
        }

        /**
         * The Lease election of the {@code k8s-native} experiment: Spring Cloud Kubernetes ({@code
         * spring-cloud-kubernetes-fabric8-leader} on the classpath) holds the Lease, this bridge adds the epoch.
         */
        @Configuration(proxyBeanMethods = false)
        @ConditionalOnClass(
                name = "org.springframework.cloud.kubernetes.commons.leader.election.events.StartLeadingEvent")
        @ConditionalOnProperty(name = LEASE_ELECTION_PROPERTY, havingValue = "true")
        static class LeaseElectionConfiguration {

            @Bean
            LeaseLeaderElection leaseLeaderElection(LeaderTerms terms, ApplicationEventPublisher publisher) {
                return new LeaseLeaderElection(terms, publisher);
            }
        }
    }

    @Configuration(proxyBeanMethods = false)
    @ConditionalOnClass(MeterRegistry.class)
    static class MetricsConfiguration {

        /** A MeterBinder: Spring Boot binds it to every meter registry there is. */
        @Bean
        LeaderMetrics leaderMetrics(LeaderState state) {
            return new LeaderMetrics(state);
        }
    }
}
