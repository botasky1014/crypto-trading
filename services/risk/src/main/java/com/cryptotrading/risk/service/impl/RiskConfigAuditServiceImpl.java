package com.cryptotrading.risk.service.impl;

import com.cryptotrading.events.audit.AuditEvent;
import com.cryptotrading.risk.client.AuditEventPublisher;
import com.cryptotrading.risk.config.RiskProperties;
import com.cryptotrading.risk.service.RiskConfigAuditService;
import java.lang.management.ManagementFactory;
import java.time.Clock;
import java.time.temporal.ChronoUnit;
import java.util.Map;
import java.util.SortedMap;
import java.util.TreeMap;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.context.properties.bind.Binder;
import org.springframework.core.env.Environment;
import org.springframework.stereotype.Service;
import tools.jackson.databind.json.JsonMapper;

/**
 * Records RISK_RULE_APPLIED when the rule parameters of this instance change (P6-T05). The new values are bound
 * from the environment here, so the record does not depend on whether {@link RiskProperties} was rebound already.
 * Every instance records its own change (the instance is named in {@code reason}); the actor is the system actor
 * {@code system:risk}. Resource {@code RISK_CONFIG:risk.yaml}.
 */
@Service
public class RiskConfigAuditServiceImpl implements RiskConfigAuditService {

    public static final String ACTION = "RISK_RULE_APPLIED";
    public static final String RESOURCE_TYPE = "RISK_CONFIG";
    public static final String RESOURCE_ID = "risk.yaml";

    private static final Logger log = LoggerFactory.getLogger(RiskConfigAuditServiceImpl.class);
    private static final JsonMapper JSON = JsonMapper.builder().build();

    private final Environment environment;
    private final AuditEventPublisher publisher;
    private final Clock clock;
    private final String application;
    private final String instance;

    private SortedMap<String, String> applied;

    public RiskConfigAuditServiceImpl(
            Environment environment,
            RiskProperties properties,
            AuditEventPublisher publisher,
            ObjectProvider<Clock> clock,
            @Value("${spring.application.name}") String application) {
        this.environment = environment;
        this.publisher = publisher;
        this.clock = clock.getIfAvailable(Clock::systemUTC);
        this.application = application;
        // e.g. 12345@host: unique per running instance.
        this.instance = ManagementFactory.getRuntimeMXBean().getName();
        this.applied = thresholds(properties);
    }

    @Override
    public synchronized void environmentChanged() {
        SortedMap<String, String> current =
                thresholds(Binder.get(environment).bindOrCreate(RiskProperties.PREFIX, RiskProperties.class));
        if (current.equals(applied)) {
            return;
        }
        SortedMap<String, String> before = applied;
        applied = current;
        SortedMap<String, String> changedBefore = new TreeMap<>();
        SortedMap<String, String> changedAfter = new TreeMap<>();
        current.forEach((key, value) -> {
            if (!value.equals(before.get(key))) {
                changedBefore.put(key, before.get(key));
                changedAfter.put(key, value);
            }
        });
        log.info("Risk rule parameters applied: {} -> {}", changedBefore, changedAfter);
        publisher.publish(AuditEvent.newBuilder()
                .setEventId(UUID.randomUUID())
                .setOccurredAt(clock.instant().truncatedTo(ChronoUnit.MICROS))
                .setProducer(application)
                .setService(application)
                .setAction(ACTION)
                .setResourceType(RESOURCE_TYPE)
                .setResourceId(RESOURCE_ID)
                .setActorType("SYSTEM")
                .setActorId("system:" + application)
                .setResult("SUCCESS")
                .setBefore(JSON.writeValueAsString(before))
                .setAfter(JSON.writeValueAsString(current))
                .setReason("applied by " + instance + ": " + String.join(", ", changedAfter.keySet()))
                .build());
    }

    /** The business thresholds (risk.yaml), by property name; plain strings so 0.10 and 0.1 compare as written. */
    static SortedMap<String, String> thresholds(RiskProperties p) {
        SortedMap<String, String> values = new TreeMap<>(Map.of(
                "max-price-deviation", p.getMaxPriceDeviation().toPlainString(),
                "max-orders-per-minute", String.valueOf(p.getMaxOrdersPerMinute()),
                "max-order-notional", p.getMaxOrderNotional().toPlainString(),
                "min-buy-notional", p.getMinBuyNotional().toPlainString(),
                "daily-loss-limit.enabled", String.valueOf(p.getDailyLossLimit().isEnabled()),
                "daily-loss-limit.ratio", p.getDailyLossLimit().getRatio().toPlainString(),
                "concentration-limit.enabled",
                        String.valueOf(p.getConcentrationLimit().isEnabled()),
                "concentration-limit.ratio",
                        p.getConcentrationLimit().getRatio().toPlainString()));
        return values;
    }
}
