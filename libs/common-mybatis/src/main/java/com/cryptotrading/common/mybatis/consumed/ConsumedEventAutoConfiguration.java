package com.cryptotrading.common.mybatis.consumed;

import com.baomidou.mybatisplus.autoconfigure.MybatisPlusAutoConfiguration;
import org.mybatis.spring.SqlSessionTemplate;
import org.springframework.boot.autoconfigure.AutoConfiguration;
import org.springframework.boot.autoconfigure.condition.ConditionalOnBean;
import org.springframework.boot.autoconfigure.condition.ConditionalOnMissingBean;
import org.springframework.context.annotation.Bean;

/** {@link ConsumedEventStore} for every service with MyBatis (the table itself is up to the service). */
@AutoConfiguration(after = MybatisPlusAutoConfiguration.class)
@ConditionalOnBean(SqlSessionTemplate.class)
public class ConsumedEventAutoConfiguration {

    @Bean
    @ConditionalOnMissingBean
    ConsumedEventStore consumedEventStore(SqlSessionTemplate sqlSessionTemplate) {
        return new ConsumedEventStore(sqlSessionTemplate);
    }
}
