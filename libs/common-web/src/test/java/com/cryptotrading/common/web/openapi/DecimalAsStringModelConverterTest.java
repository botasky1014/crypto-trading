package com.cryptotrading.common.web.openapi;

import static org.assertj.core.api.Assertions.assertThat;

import io.swagger.v3.core.converter.AnnotatedType;
import io.swagger.v3.core.converter.ModelConverters;
import io.swagger.v3.oas.models.media.Schema;
import java.math.BigDecimal;
import java.util.List;
import java.util.Map;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.Test;

class DecimalAsStringModelConverterTest {

    record Quote(BigDecimal price, @Nullable BigDecimal change, List<BigDecimal> levels, long count) {}

    @SuppressWarnings("rawtypes")
    static Map<String, Schema> properties() {
        ModelConverters converters = new ModelConverters(true);
        converters.addConverter(new DecimalAsStringModelConverter());
        converters.addConverter(new NullabilityModelConverter());
        return converters.readAll(new AnnotatedType(Quote.class)).get("Quote").getProperties();
    }

    @Test
    void amountsAreDecimalStrings() {
        Schema price = properties().get("price");

        assertThat(price.getTypes()).containsExactly("string");
        assertThat(price.getFormat()).isEqualTo("decimal");
        assertThat(properties().get("levels").getItems().getTypes()).containsExactly("string");
    }

    @Test
    void nullableAmountsAllowNull() {
        assertThat(properties().get("change").getTypes()).containsExactlyInAnyOrder("string", "null");
    }

    @Test
    void otherNumbersStayNumbers() {
        assertThat(properties().get("count").getTypes()).containsExactly("integer");
    }
}
