package com.cryptotrading.common.mybatis.outbox;

import com.baomidou.mybatisplus.autoconfigure.MybatisPlusAutoConfiguration;
import org.mybatis.spring.SqlSessionTemplate;
import org.springframework.boot.autoconfigure.AutoConfiguration;
import org.springframework.boot.autoconfigure.condition.ConditionalOnBean;
import org.springframework.boot.autoconfigure.condition.ConditionalOnMissingBean;
import org.springframework.context.annotation.Bean;

/**
 * {@link OutboxStore} and {@link OutboxWriter} for every service with MyBatis (the table itself is up to the
 * service). Delivery is in common-kafka.
 */
@AutoConfiguration(after = MybatisPlusAutoConfiguration.class)
@ConditionalOnBean(SqlSessionTemplate.class)
public class OutboxAutoConfiguration {

    @Bean
    @ConditionalOnMissingBean
    OutboxStore outboxStore(SqlSessionTemplate sqlSessionTemplate) {
        return new OutboxStore(sqlSessionTemplate);
    }

    @Bean
    @ConditionalOnMissingBean
    OutboxWriter outboxWriter(OutboxStore store) {
        return new OutboxWriter(store);
    }
}
