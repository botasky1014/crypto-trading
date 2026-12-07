package com.cryptotrading.common.mybatis.outbox;

import lombok.Getter;
import lombok.Setter;
import org.jspecify.annotations.Nullable;

/** Result row of {@link OutboxMapper#stats}. */
@Getter
@Setter
class OutboxStatsRow {

    private long pending;
    private long stuck;
    private @Nullable Long oldestAgeMillis;
}
