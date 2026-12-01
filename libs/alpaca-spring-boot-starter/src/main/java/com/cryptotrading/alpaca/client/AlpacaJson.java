package com.cryptotrading.alpaca.client;

import com.fasterxml.jackson.annotation.JsonFormat;
import com.fasterxml.jackson.annotation.JsonInclude;
import java.math.BigDecimal;
import tools.jackson.core.StreamWriteFeature;
import tools.jackson.databind.DeserializationFeature;
import tools.jackson.databind.PropertyNamingStrategies;
import tools.jackson.databind.cfg.EnumFeature;
import tools.jackson.databind.json.JsonMapper;

/**
 * JSON settings of the Alpaca APIs, separate from the service's own mapper.
 *
 * <ul>
 *   <li>snake_case names; unknown fields are ignored (Alpaca adds fields over time);
 *   <li>decimals: the Trading API sends strings, market data sends JSON numbers; both are read into
 *       {@link BigDecimal} without going through {@code double}. Requests send plain strings
 *       ({@code "0.0001"}, never {@code 1E-4});
 *   <li>unknown enum values become the enum's {@code UNRECOGNIZED} constant;
 *   <li>null fields are left out of requests.
 * </ul>
 */
public final class AlpacaJson {

    private AlpacaJson() {}

    public static JsonMapper mapper() {
        return JsonMapper.builder()
                .propertyNamingStrategy(PropertyNamingStrategies.SNAKE_CASE)
                .disable(DeserializationFeature.FAIL_ON_UNKNOWN_PROPERTIES)
                .enable(DeserializationFeature.USE_BIG_DECIMAL_FOR_FLOATS)
                .enable(EnumFeature.READ_UNKNOWN_ENUM_VALUES_USING_DEFAULT_VALUE)
                .withConfigOverride(
                        BigDecimal.class, o -> o.setFormat(JsonFormat.Value.forShape(JsonFormat.Shape.STRING)))
                .enable(StreamWriteFeature.WRITE_BIGDECIMAL_AS_PLAIN)
                .changeDefaultPropertyInclusion(i -> i.withValueInclusion(JsonInclude.Include.NON_NULL))
                .build();
    }
}
