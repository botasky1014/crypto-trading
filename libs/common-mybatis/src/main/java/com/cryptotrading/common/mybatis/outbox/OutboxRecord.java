package com.cryptotrading.common.mybatis.outbox;

import java.util.Map;

/**
 * A pending message read back by the dispatcher.
 *
 * @param id row id; messages of one key are delivered in id order
 * @param message what was written
 * @param attempts delivery attempts so far (failed ones; 0 for a new message)
 */
public record OutboxRecord(long id, OutboxMessage message, int attempts) {

    public String topic() {
        return message.topic();
    }

    public String key() {
        return message.key();
    }

    public Map<String, String> headers() {
        return message.headers();
    }
}
