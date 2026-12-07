package com.cryptotrading.common.mybatis.outbox;

import lombok.Getter;
import lombok.Setter;
import org.jspecify.annotations.Nullable;

/** Result row of {@link OutboxMapper#claimHeads} and {@link OutboxMapper#claimFollowers}; converted to {@link OutboxRecord} by {@link OutboxStore}. */
@Getter
@Setter
class OutboxRow {

    private long id;
    private @Nullable String topic;
    private @Nullable String msgKey;
    private @Nullable String payloadType;
    private byte @Nullable [] payload;
    private @Nullable String headers;
    private int attempts;
}
