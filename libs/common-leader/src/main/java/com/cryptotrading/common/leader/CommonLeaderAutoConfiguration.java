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
    static class ElectionConfiguration {

        @Bean
        LeaderIdentity leaderIdentity() {
            return LeaderIdentity.create();
        }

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
        LeaderEpochRepository leaderEpochRepository(
                DataSource dataSource, PlatformTransactionManager transactionManager, ObjectProvider<Clock> clock) {
            return new LeaderEpochRepository(
                    new JdbcTemplate(dataSource), transactionManager, clock.getIfAvailable(Clock::systemUTC));
        }

        @Bean
        LeaderElection leaderElection(
                LeaderIdentity identity,
                LeaderState state,
                LeaderEpochRepository epochs,
                ApplicationEventPublisher publisher,
                DefaultLockRepository leaderLockRepository,
                LeaderProperties properties) {
            return new LeaderElection(
                    new EpochCandidate(identity, state, epochs, publisher), leaderLockRepository, properties);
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
