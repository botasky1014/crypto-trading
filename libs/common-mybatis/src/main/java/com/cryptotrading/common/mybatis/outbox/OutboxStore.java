package com.cryptotrading.common.mybatis.outbox;

import java.time.Duration;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import org.apache.ibatis.session.Configuration;
import org.jspecify.annotations.Nullable;
import org.mybatis.spring.SqlSessionTemplate;
import tools.jackson.core.type.TypeReference;
import tools.jackson.databind.json.JsonMapper;

/**
 * MyBatis access to table {@code outbox} (SQL in {@code db/fragments/outbox.sql} of this library). Joins the
 * caller's Spring transaction through {@link SqlSessionTemplate}.
 *
 * <p>Services write through {@link OutboxWriter} (or common-kafka's {@code EventOutbox}); the other methods are
 * for the dispatcher of common-kafka.
 */
public class OutboxStore {

    /** Longest error text kept in {@code last_error}. */
    static final int MAX_ERROR_LENGTH = 2000;

    private static final JsonMapper JSON = JsonMapper.builder().build();
    private static final TypeReference<Map<String, String>> HEADERS = new TypeReference<>() {};

    private final OutboxMapper mapper;

    public OutboxStore(SqlSessionTemplate sqlSessionTemplate) {
        // Added to MyBatis directly: a @MapperScan or MapperFactoryBean in a library would switch off the
        // service's own automatic @Mapper scan.
        Configuration configuration = sqlSessionTemplate.getConfiguration();
        if (!configuration.hasMapper(OutboxMapper.class)) {
            configuration.addMapper(OutboxMapper.class);
        }
        this.mapper = sqlSessionTemplate.getMapper(OutboxMapper.class);
    }

    /** Inserts a pending message (in the caller's transaction). */
    public void insert(OutboxMessage message) {
        mapper.insert(
                message.topic(),
                message.key(),
                message.payloadType(),
                message.payload(),
                JSON.writeValueAsString(message.headers()));
    }

    /**
     * Locks up to {@code limit} due messages for delivery, sorted by id: the first pending message of as many keys
     * as possible (keys held by another instance are skipped), then the following messages of those keys. Messages
     * of a key therefore always go out from one instance in order, while different keys spread over the instances.
     * Must run in a transaction, which holds the locks while the messages are sent.
     */
    public List<OutboxRecord> claim(int limit) {
        List<OutboxRow> heads = mapper.claimHeads(limit);
        List<OutboxRow> rows = new ArrayList<>(heads);
        if (!heads.isEmpty() && heads.size() < limit) {
            rows.addAll(mapper.claimFollowers(heads, limit - heads.size()));
        }
        return rows.stream()
                .sorted(Comparator.comparingLong(OutboxRow::getId))
                .map(OutboxStore::toRecord)
                .toList();
    }

    public void markSent(List<Long> ids) {
        if (!ids.isEmpty()) {
            mapper.markSent(ids);
        }
    }

    /** Counts a failed attempt; the message is due again after {@code delay}. */
    public void markFailed(long id, Duration delay, String error) {
        String text = error.length() > MAX_ERROR_LENGTH ? error.substring(0, MAX_ERROR_LENGTH) : error;
        mapper.markFailed(id, delay.toMillis(), text);
    }

    /**
     * Deletes messages delivered longer than {@code retention} ago, at most {@code limit} rows per call.
     *
     * @return rows deleted
     */
    public int deleteSent(Duration retention, int limit) {
        return mapper.deleteSent(retention.toMillis(), limit);
    }

    /** Pending messages, those that failed at least {@code stuckAttempts} times, and the oldest one's age. */
    public OutboxStats stats(int stuckAttempts) {
        OutboxStatsRow row = mapper.stats(stuckAttempts);
        Long oldest = row.getOldestAgeMillis();
        return new OutboxStats(
                row.getPending(), row.getStuck(), Optional.ofNullable(oldest).map(Duration::ofMillis));
    }

    /** Whether the service created the table (the dispatcher only runs then). */
    public boolean tableExists() {
        return mapper.tableExists();
    }

    private static OutboxRecord toRecord(OutboxRow row) {
        OutboxMessage message = new OutboxMessage(
                required(row.getTopic(), "topic"),
                required(row.getMsgKey(), "msg_key"),
                required(row.getPayloadType(), "payload_type"),
                Objects.requireNonNull(row.getPayload(), "payload"),
                headers(row.getHeaders()));
        return new OutboxRecord(row.getId(), message, row.getAttempts());
    }

    private static Map<String, String> headers(@Nullable String json) {
        return json == null || json.isBlank() ? Map.of() : JSON.readValue(json, HEADERS);
    }

    private static String required(@Nullable String value, String column) {
        return Objects.requireNonNull(value, column);
    }
}
