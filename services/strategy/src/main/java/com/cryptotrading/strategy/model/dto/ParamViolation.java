package com.cryptotrading.strategy.model.dto;

/**
 * A parameter that is not valid, in the {@code errors} field of a 400 {@code INVALID_STRATEGY_PARAMS}.
 *
 * @param field parameter name ({@code params} for the object itself)
 * @param rule JSON Schema keyword (e.g. {@code required}, {@code minimum}, {@code pattern}) or a rule checked in code
 *     (e.g. {@code greaterThanFast}, {@code minNotional}); the frontend translates it
 */
public record ParamViolation(String field, String rule) {}
