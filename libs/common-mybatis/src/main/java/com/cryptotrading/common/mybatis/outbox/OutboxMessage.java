package com.cryptotrading.common.mybatis.outbox;

import java.util.Arrays;
import java.util.Map;

/**
 * A message to deliver: destination, key, encoded payload and message headers. Written by {@link
 * OutboxWriter}; the payload encoding is up to the caller (common-kafka writes Avro).
 */
public final class OutboxMessage {

    private final String topic;
    private final String key;
    private final String payloadType;
    private final byte[] payload;
    private final Map<String, String> headers;

    /**
     * @param topic Kafka topic
     * @param key Kafka message key; messages with the same topic and key are delivered in the order they were
     *     written
     * @param payloadType what the payload is (common-kafka: the generated event class)
     * @param payload encoded payload
     * @param headers message headers (text values)
     */
    public OutboxMessage(String topic, String key, String payloadType, byte[] payload, Map<String, String> headers) {
        this.topic = topic;
        this.key = key;
        this.payloadType = payloadType;
        this.payload = payload.clone();
        this.headers = Map.copyOf(headers);
    }

    public String topic() {
        return topic;
    }

    public String key() {
        return key;
    }

    public String payloadType() {
        return payloadType;
    }

    public byte[] payload() {
        return payload.clone();
    }

    public Map<String, String> headers() {
        return headers;
    }

    @Override
    public String toString() {
        return "OutboxMessage[topic=" + topic + ", key=" + key + ", payloadType=" + payloadType + ", payload="
                + payload.length + " bytes, headers=" + headers.keySet() + "]";
    }

    @Override
    public boolean equals(Object other) {
        return other instanceof OutboxMessage that
                && topic.equals(that.topic)
                && key.equals(that.key)
                && payloadType.equals(that.payloadType)
                && Arrays.equals(payload, that.payload)
                && headers.equals(that.headers);
    }

    @Override
    public int hashCode() {
        return 31 * (31 * (31 * topic.hashCode() + key.hashCode()) + payloadType.hashCode()) + Arrays.hashCode(payload);
    }
}
