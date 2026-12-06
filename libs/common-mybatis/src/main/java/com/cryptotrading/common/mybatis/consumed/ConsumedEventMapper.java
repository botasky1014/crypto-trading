package com.cryptotrading.common.mybatis.consumed;

import org.apache.ibatis.annotations.Insert;
import org.apache.ibatis.annotations.Param;

/**
 * Table {@code consumed_event} (design.md 5.3.3, 6.1). Registered by {@link ConsumedEventStore}, not by the
 * service's mapper scan.
 */
interface ConsumedEventMapper {

    /**
     * Inserts the mark unless it exists (concurrency-safe; a duplicate waits for the first transaction and
     * then inserts nothing).
     *
     * @return 1 when inserted, 0 when the event was already there
     */
    @Insert("INSERT INTO consumed_event (consumer, event_id) VALUES (#{consumer}, CAST(#{eventId} AS uuid))"
            + " ON CONFLICT DO NOTHING")
    int insertIfAbsent(@Param("consumer") String consumer, @Param("eventId") String eventId);
}
