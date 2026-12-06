package com.cryptotrading.common.mybatis.consumed;

import java.util.UUID;
import org.apache.ibatis.session.Configuration;
import org.mybatis.spring.SqlSessionTemplate;

/**
 * MyBatis access to table {@code consumed_event} (design.md 5.3.3): which events a consumer has handled.
 * The table is created by the service's Flyway migration, from {@code db/fragments/consumed_event.sql} of
 * this library. Joins the caller's Spring transaction through {@link SqlSessionTemplate}.
 *
 * <p>Services use it through common-kafka's {@code ConsumedEvents}, which checks that a transaction is active.
 */
public class ConsumedEventStore {

    private final ConsumedEventMapper mapper;

    public ConsumedEventStore(SqlSessionTemplate sqlSessionTemplate) {
        // Added to MyBatis directly: a @MapperScan or MapperFactoryBean in a library would switch off the
        // service's own automatic @Mapper scan.
        Configuration configuration = sqlSessionTemplate.getConfiguration();
        if (!configuration.hasMapper(ConsumedEventMapper.class)) {
            configuration.addMapper(ConsumedEventMapper.class);
        }
        this.mapper = sqlSessionTemplate.getMapper(ConsumedEventMapper.class);
    }

    /** Returns {@code true} when the mark was inserted, {@code false} when it already existed. */
    public boolean insertIfAbsent(String consumer, UUID eventId) {
        return mapper.insertIfAbsent(consumer, eventId.toString()) == 1;
    }
}
