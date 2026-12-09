package com.cryptotrading.common.audit;

import java.lang.reflect.Method;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import org.jspecify.annotations.Nullable;
import org.springframework.context.expression.MethodBasedEvaluationContext;
import org.springframework.core.DefaultParameterNameDiscoverer;
import org.springframework.core.ParameterNameDiscoverer;
import org.springframework.expression.EvaluationException;
import org.springframework.expression.Expression;
import org.springframework.expression.spel.standard.SpelExpressionParser;

/** Evaluates the SpEL attributes of {@link Audited}: method parameters by name and {@code #result}. */
final class AuditExpressions {

    static final String RESULT = "result";

    private final SpelExpressionParser parser = new SpelExpressionParser();
    private final ParameterNameDiscoverer parameterNames = new DefaultParameterNameDiscoverer();
    private final Map<String, Expression> cache = new ConcurrentHashMap<>();

    /**
     * The expression's value as text; null for an empty expression or a null value.
     *
     * @throws EvaluationException when the expression cannot be evaluated
     */
    @Nullable
    String text(String expression, Method method, @Nullable Object[] args, @Nullable Object result) {
        if (expression.isBlank()) {
            return null;
        }
        MethodBasedEvaluationContext context = new MethodBasedEvaluationContext(null, method, args, parameterNames);
        context.setVariable(RESULT, result);
        Object value =
                cache.computeIfAbsent(expression, parser::parseExpression).getValue(context);
        if (value == null) {
            return null;
        }
        String text = value.toString();
        return text.isBlank() ? null : text;
    }

    /** The expression's value as a boolean; false for an empty expression or a null value. */
    boolean test(String expression, Method method, @Nullable Object[] args, @Nullable Object result) {
        if (expression.isBlank()) {
            return false;
        }
        MethodBasedEvaluationContext context = new MethodBasedEvaluationContext(null, method, args, parameterNames);
        context.setVariable(RESULT, result);
        return Boolean.TRUE.equals(
                cache.computeIfAbsent(expression, parser::parseExpression).getValue(context, Boolean.class));
    }

    /** Like {@link #text}, but null when the expression fails (e.g. {@code #result.id} before the call). */
    @Nullable
    String textOrNull(String expression, Method method, @Nullable Object[] args, @Nullable Object result) {
        try {
            return text(expression, method, args, result);
        } catch (EvaluationException e) {
            return null;
        }
    }
}
