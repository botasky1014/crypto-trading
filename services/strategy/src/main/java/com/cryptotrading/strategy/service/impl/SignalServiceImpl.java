package com.cryptotrading.strategy.service.impl;

import com.cryptotrading.common.kafka.outbox.EventOutbox;
import com.cryptotrading.events.Topics;
import com.cryptotrading.events.strategy.StrategySignal;
import com.cryptotrading.strategy.mapper.SignalMapper;
import com.cryptotrading.strategy.model.dto.RunningInstance;
import com.cryptotrading.strategy.model.dto.SignalDraft;
import com.cryptotrading.strategy.model.entity.Signal;
import com.cryptotrading.strategy.service.SignalService;
import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.MeterRegistry;
import java.math.BigDecimal;
import java.time.Clock;
import java.time.temporal.ChronoUnit;
import java.util.Collection;
import java.util.HashMap;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;
import org.jspecify.annotations.Nullable;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.core.env.Environment;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
public class SignalServiceImpl implements SignalService {

    private static final Logger log = LoggerFactory.getLogger(SignalServiceImpl.class);

    private static final int STORAGE_SCALE = 18;

    private final SignalMapper signals;
    private final EventOutbox outbox;
    private final MeterRegistry meters;
    private final Clock clock;
    private final String producer;

    public SignalServiceImpl(
            SignalMapper signals,
            EventOutbox outbox,
            MeterRegistry meters,
            Environment environment,
            ObjectProvider<Clock> clock) {
        this.signals = signals;
        this.outbox = outbox;
        this.meters = meters;
        this.clock = clock.getIfAvailable(Clock::systemUTC);
        this.producer = environment.getProperty("spring.application.name", "strategy");
    }

    /** The row and its {@code strategy.signals} message in one transaction (P7-T09); nothing when the id exists. */
    @Override
    @Transactional
    public boolean record(RunningInstance instance, String id, SignalDraft draft) {
        Signal signal = new Signal();
        signal.setId(id);
        signal.setInstanceId(instance.id());
        signal.setUserId(instance.userId());
        signal.setSymbol(instance.symbol());
        signal.setAction(draft.action());
        signal.setSide(draft.side());
        signal.setOrderType(draft.orderType());
        signal.setQty(draft.qty());
        signal.setNotional(draft.notional());
        signal.setLimitPrice(draft.limitPrice());
        signal.setReason(draft.reason());
        signal.setTriggeredAt(draft.triggeredAt());
        if (signals.insertIfAbsent(signal) != 1) {
            return false;
        }
        outbox.publish(Topics.STRATEGY_SIGNALS, Long.toString(instance.id()), event(instance, id, draft));
        Counter.builder("strategy_signals")
                .description("Signals of the strategy instances")
                .tag("strategy_type", instance.type().name())
                .tag("action", draft.action())
                .register(meters)
                .increment();
        log.info(
                "Signal {} of strategy instance {}: {} at {} ({})",
                id,
                instance.id(),
                draft.action(),
                draft.triggeredAt(),
                draft.reason());
        return true;
    }

    private StrategySignal event(RunningInstance instance, String id, SignalDraft draft) {
        return StrategySignal.newBuilder()
                .setEventId(UUID.randomUUID())
                .setEventType("StrategySignal")
                .setOccurredAt(clock.instant().truncatedTo(ChronoUnit.MICROS))
                .setProducer(producer)
                .setSignalId(id)
                .setInstanceId(instance.id())
                .setStrategyType(instance.type().name())
                .setUserId(instance.userId())
                .setSymbol(instance.symbol())
                .setAction(draft.action())
                .setSide(draft.side())
                .setOrderType(draft.orderType())
                .setQty(storage(draft.qty()))
                .setNotional(storage(draft.notional()))
                .setLimitPrice(storage(draft.limitPrice()))
                .setReason(draft.reason())
                .setTriggeredAt(draft.triggeredAt().truncatedTo(ChronoUnit.MICROS))
                .build();
    }

    private static @Nullable BigDecimal storage(@Nullable BigDecimal value) {
        return value == null ? null : value.setScale(STORAGE_SCALE);
    }

    @Override
    public Map<String, String> orderStatuses(Collection<String> ids) {
        if (ids.isEmpty()) {
            return Map.of();
        }
        Map<String, String> statuses = new HashMap<>();
        for (Signal signal : signals.selectWithStatus(ids)) {
            statuses.put(Objects.requireNonNull(signal.getId()), Objects.requireNonNull(signal.getOrderStatus()));
        }
        return statuses;
    }
}
