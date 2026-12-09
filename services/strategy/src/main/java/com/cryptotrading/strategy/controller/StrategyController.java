package com.cryptotrading.strategy.controller;

import com.cryptotrading.common.web.paging.PageResponse;
import com.cryptotrading.common.web.security.CurrentUser;
import com.cryptotrading.strategy.model.dto.CreateStrategyRequest;
import com.cryptotrading.strategy.model.dto.SignalView;
import com.cryptotrading.strategy.model.dto.StrategyTypeView;
import com.cryptotrading.strategy.model.dto.StrategyView;
import com.cryptotrading.strategy.model.dto.UpdateStrategyRequest;
import com.cryptotrading.strategy.service.StrategyService;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import java.util.List;
import org.springframework.http.HttpStatus;
import org.springframework.validation.annotation.Validated;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

/** The signed-in user's strategy instances (design.md 5.7, 7.1, P7-T04). */
@RestController
@RequestMapping("/api/strategies")
@Validated
@Tag(name = "strategies", description = "Strategy instances and their signals")
public class StrategyController {

    private final StrategyService strategies;

    public StrategyController(StrategyService strategies) {
        this.strategies = strategies;
    }

    @GetMapping("/types")
    @Operation(summary = "Built-in strategy types and the JSON Schema of their parameters")
    public List<StrategyTypeView> types() {
        return strategies.types();
    }

    @GetMapping
    @Operation(summary = "The user's strategy instances, oldest first")
    public List<StrategyView> list() {
        return strategies.list(CurrentUser.get().id());
    }

    @GetMapping("/{id}")
    @Operation(summary = "One strategy instance; 404 STRATEGY_NOT_FOUND")
    public StrategyView get(@PathVariable long id) {
        return strategies.get(CurrentUser.get().id(), id);
    }

    @PostMapping
    @ResponseStatus(HttpStatus.CREATED)
    @Operation(
            summary = "Create a strategy instance (PAUSED; audited STRATEGY_CREATE)",
            description = "400 INVALID_STRATEGY_PARAMS with `errors` (field, rule), 400 SYMBOL_NOT_TRADABLE,"
                    + " 503 PAIR_RULES_UNAVAILABLE")
    public StrategyView create(@Valid @RequestBody CreateStrategyRequest request) {
        return strategies.create(CurrentUser.get().id(), request);
    }

    @PutMapping("/{id}")
    @Operation(
            summary = "Change the pair and parameters of a paused instance (audited STRATEGY_UPDATE)",
            description = "409 STRATEGY_RUNNING while it runs; otherwise the errors of create")
    public StrategyView update(@PathVariable long id, @Valid @RequestBody UpdateStrategyRequest request) {
        return strategies.update(CurrentUser.get().id(), id, request);
    }

    @DeleteMapping("/{id}")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    @Operation(summary = "Delete a paused instance (audited STRATEGY_DELETE); 409 STRATEGY_RUNNING while it runs")
    public void delete(@PathVariable long id) {
        strategies.delete(CurrentUser.get().id(), id);
    }

    @PostMapping("/{id}/start")
    @Operation(
            summary = "Start an instance (audited STRATEGY_START)",
            description = "409 STRATEGY_LIMIT_REACHED with `limit` when the user already runs that many instances")
    public StrategyView start(@PathVariable long id) {
        return strategies.start(CurrentUser.get().id(), id);
    }

    @PostMapping("/{id}/pause")
    @Operation(summary = "Pause an instance (audited STRATEGY_PAUSE)")
    public StrategyView pause(@PathVariable long id) {
        return strategies.pause(CurrentUser.get().id(), id);
    }

    @GetMapping("/{id}/signals")
    @Operation(summary = "Signals of an instance, newest first")
    public PageResponse<SignalView> signals(
            @PathVariable long id,
            @RequestParam(defaultValue = "1") @Min(1) int page,
            @RequestParam(defaultValue = "" + PageResponse.DEFAULT_SIZE) @Min(1) @Max(PageResponse.MAX_SIZE) int size) {
        return strategies.signals(CurrentUser.get().id(), id, page, size);
    }
}
