package com.cryptotrading.strategy.service.impl;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.extension.plugins.pagination.Page;
import com.cryptotrading.common.core.error.BusinessException;
import com.cryptotrading.common.web.paging.PageResponse;
import com.cryptotrading.strategy.client.PairRulesClient;
import com.cryptotrading.strategy.config.StrategyProperties;
import com.cryptotrading.strategy.exception.StrategyErrorCode;
import com.cryptotrading.strategy.mapper.SignalMapper;
import com.cryptotrading.strategy.mapper.StrategyDefMapper;
import com.cryptotrading.strategy.mapper.StrategyInstanceMapper;
import com.cryptotrading.strategy.model.dto.CreateStrategyRequest;
import com.cryptotrading.strategy.model.dto.PairRules;
import com.cryptotrading.strategy.model.dto.ParamViolation;
import com.cryptotrading.strategy.model.dto.SignalView;
import com.cryptotrading.strategy.model.dto.StrategyTypeView;
import com.cryptotrading.strategy.model.dto.StrategyView;
import com.cryptotrading.strategy.model.dto.UpdateStrategyRequest;
import com.cryptotrading.strategy.model.entity.Signal;
import com.cryptotrading.strategy.model.entity.StrategyDef;
import com.cryptotrading.strategy.model.entity.StrategyInstance;
import com.cryptotrading.strategy.model.enums.StrategyStatus;
import com.cryptotrading.strategy.model.enums.StrategyType;
import com.cryptotrading.strategy.service.StrategyService;
import com.cryptotrading.strategy.strategy.ParamsSchemas;
import com.cryptotrading.strategy.strategy.StrategyParams;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import org.springframework.dao.DataAccessException;
import org.springframework.stereotype.Service;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.node.ArrayNode;
import tools.jackson.databind.node.ObjectNode;

/**
 * Strategy instances (P7-T04). Reads and checks run here; every change goes through {@link StrategyRecords} (one
 * audited transaction each) after the instance was found among the user's own.
 */
@Service
public class StrategyServiceImpl implements StrategyService {

    private final StrategyDefMapper definitions;
    private final StrategyInstanceMapper instances;
    private final SignalMapper signals;
    private final StrategyRecords records;
    private final ParamsSchemas schemas;
    private final PairRulesClient pairRules;
    private final StrategyProperties properties;

    public StrategyServiceImpl(
            StrategyDefMapper definitions,
            StrategyInstanceMapper instances,
            SignalMapper signals,
            StrategyRecords records,
            ParamsSchemas schemas,
            PairRulesClient pairRules,
            StrategyProperties properties) {
        this.definitions = definitions;
        this.instances = instances;
        this.signals = signals;
        this.records = records;
        this.schemas = schemas;
        this.pairRules = pairRules;
        this.properties = properties;
    }

    @Override
    public List<StrategyTypeView> types() {
        return definitions.selectList(null).stream()
                .sorted(Comparator.comparing(def -> Objects.requireNonNull(def.getType())))
                .map(def -> new StrategyTypeView(
                        Objects.requireNonNull(def.getType()), StrategyJson.object(offeredSchema(def))))
                .toList();
    }

    @Override
    public List<StrategyView> list(String userId) {
        Map<Long, Long> counts = new HashMap<>();
        for (Map<String, Object> row : instances.countSignals(userId)) {
            counts.put(
                    ((Number) Objects.requireNonNull(row.get("instance_id"))).longValue(),
                    ((Number) Objects.requireNonNull(row.get("n"))).longValue());
        }
        return instances.selectByUser(userId).stream()
                .map(instance -> view(instance, counts.getOrDefault(instance.getId(), 0L)))
                .toList();
    }

    @Override
    public StrategyView get(String userId, long id) {
        return view(owned(userId, id));
    }

    @Override
    public StrategyView create(String userId, CreateStrategyRequest request) {
        String params = checked(request.type(), request.symbol(), request.params());
        return view(records.create(userId, request.type(), request.symbol(), params), 0);
    }

    @Override
    public StrategyView update(String userId, long id, UpdateStrategyRequest request) {
        StrategyInstance current = owned(userId, id);
        String params = checked(Objects.requireNonNull(current.getType()), request.symbol(), request.params());
        return view(records.update(userId, id, request.symbol(), params));
    }

    @Override
    public void delete(String userId, long id) {
        owned(userId, id);
        records.delete(userId, id);
    }

    @Override
    public StrategyView start(String userId, long id) {
        StrategyInstance current = owned(userId, id);
        if (current.getStatus() != StrategyStatus.RUNNING) {
            // P7-T07: the pair rules (e.g. its minimum order value) may have changed since the last update.
            checked(
                    Objects.requireNonNull(current.getType()),
                    Objects.requireNonNull(current.getSymbol()),
                    StrategyJson.object(Objects.requireNonNull(current.getParams())));
        }
        return view(records.start(userId, id));
    }

    @Override
    public StrategyView pause(String userId, long id) {
        owned(userId, id);
        return view(records.pause(userId, id));
    }

    @Override
    public int pauseAll(String userId) {
        List<Long> running = instances.selectRunningIdsOfUser(userId);
        for (long id : running) {
            records.pause(userId, id);
        }
        return running.size();
    }

    @Override
    public PageResponse<SignalView> signals(String userId, long id, int page, int size) {
        owned(userId, id);
        Page<Signal> result = signals.selectPage(
                Page.of(page, size),
                new LambdaQueryWrapper<Signal>()
                        .eq(Signal::getInstanceId, id)
                        .orderByDesc(Signal::getTriggeredAt)
                        .orderByDesc(Signal::getId));
        List<SignalView> items =
                result.getRecords().stream().map(StrategyServiceImpl::view).toList();
        return new PageResponse<>(items, page, size, result.getTotal());
    }

    static BusinessException notFound(long id) {
        return new BusinessException(StrategyErrorCode.STRATEGY_NOT_FOUND, "No strategy " + id);
    }

    private StrategyInstance owned(String userId, long id) {
        StrategyInstance instance = instances.selectOwned(id, userId);
        if (instance == null) {
            throw notFound(id);
        }
        return instance;
    }

    /**
     * The parameters as stored, after the pair, the type's JSON Schema and the rules a schema cannot express were
     * checked; 400 with all violations otherwise.
     */
    private String checked(StrategyType type, String symbol, Map<String, Object> params) {
        PairRules pair = pair(symbol);
        JsonNode tree = StrategyJson.tree(params);
        List<ParamViolation> violations = schemas.check(schema(type), tree);
        if (violations.isEmpty()) {
            violations =
                    StrategyParams.check(type, tree, pair, properties.getDca().getIntervals());
        }
        if (!violations.isEmpty()) {
            throw new BusinessException(
                            StrategyErrorCode.INVALID_STRATEGY_PARAMS, "The strategy parameters are not valid")
                    .withProperty("errors", violations);
        }
        return StrategyJson.write(tree);
    }

    private PairRules pair(String symbol) {
        try {
            return pairRules
                    .find(symbol)
                    .orElseThrow(() -> new BusinessException(
                            StrategyErrorCode.SYMBOL_NOT_TRADABLE, "Pair " + symbol + " is not tradable"));
        } catch (DataAccessException e) {
            throw new BusinessException(
                    StrategyErrorCode.PAIR_RULES_UNAVAILABLE, "The pair rules could not be read", e);
        }
    }

    private String schema(StrategyType type) {
        StrategyDef def = definitions.selectById(type);
        return Objects.requireNonNull(
                Objects.requireNonNull(def, "strategy_def " + type).getParamsSchema());
    }

    /** The schema the frontend builds its form from: the DCA intervals narrowed to those strategy.yaml allows. */
    private JsonNode offeredSchema(StrategyDef def) {
        JsonNode schema = StrategyJson.parse(Objects.requireNonNull(def.getParamsSchema()));
        if (def.getType() == StrategyType.DCA
                && schema.path("properties").path("interval").get("enum") instanceof ArrayNode values) {
            List<String> allowed = properties.getDca().getIntervals();
            ArrayNode offered = values.arrayNode();
            values.forEach(value -> {
                if (allowed.contains(value.asString())) {
                    offered.add(value);
                }
            });
            ((ObjectNode) schema.path("properties").path("interval")).set("enum", offered);
        }
        return schema;
    }

    private StrategyView view(StrategyInstance instance) {
        long count = signals.selectCount(new LambdaQueryWrapper<Signal>().eq(Signal::getInstanceId, instance.getId()));
        return view(instance, count);
    }

    private static StrategyView view(StrategyInstance instance, long signalCount) {
        return new StrategyView(
                Objects.requireNonNull(instance.getId()),
                Objects.requireNonNull(instance.getType()),
                Objects.requireNonNull(instance.getSymbol()),
                StrategyJson.object(Objects.requireNonNull(instance.getParams())),
                instance.getStatus(),
                instance.getNextRunAt(),
                instance.getStartedAt(),
                instance.getPausedAt(),
                Objects.requireNonNull(instance.getCreatedAt()),
                Objects.requireNonNull(instance.getUpdatedAt()),
                signalCount);
    }

    private static SignalView view(Signal signal) {
        return new SignalView(
                Objects.requireNonNull(signal.getId()),
                Objects.requireNonNull(signal.getAction()),
                signal.getSide(),
                signal.getOrderType(),
                signal.getQty(),
                signal.getNotional(),
                signal.getLimitPrice(),
                signal.getReason(),
                Objects.requireNonNull(signal.getTriggeredAt()),
                signal.getOrderId(),
                signal.getOrderStatus());
    }
}
