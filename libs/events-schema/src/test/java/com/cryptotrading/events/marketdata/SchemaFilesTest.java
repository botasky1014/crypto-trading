package com.cryptotrading.events.marketdata;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Map;
import org.apache.avro.Schema;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.json.JsonMapper;

/**
 * Each .avsc file must be exactly the schema of its generated class (same properties, same key order).
 * scripts/schema-register.sh registers the files, while the serializer looks its schema up by the class's
 * schema text: any difference (e.g. a missing {@code "avro.java.string": "String"}, which the compiler adds
 * for {@code stringType = String}) makes the lookup fail at runtime with "Could not resolve artifact
 * reference by content".
 */
class SchemaFilesTest {

    static final Path DIR = Path.of("src/main/avro/marketdata");

    static final Map<String, Schema> CLASSES = Map.of(
            "MarketTrade.avsc", MarketTrade.getClassSchema(),
            "MarketQuote.avsc", MarketQuote.getClassSchema(),
            "OrderBookSnapshot.avsc", OrderBookSnapshot.getClassSchema(),
            "Bar.avsc", Bar.getClassSchema());

    final JsonMapper json = JsonMapper.builder().build();

    @Test
    void everySchemaFileIsCovered() throws IOException {
        try (var files = Files.list(DIR)) {
            assertThat(files.map(file -> file.getFileName().toString()))
                    .containsExactlyInAnyOrderElementsOf(CLASSES.keySet());
        }
    }

    @Test
    void fileIsTheGeneratedClassSchemaCharacterForCharacter() throws IOException {
        for (var entry : CLASSES.entrySet()) {
            // What `jq -c` makes of the file (scripts/schema-register.sh) vs what the serializer sends.
            String compactFile =
                    json.readTree(Files.readString(DIR.resolve(entry.getKey()))).toString();
            assertThat(compactFile)
                    .as(entry.getKey())
                    .isEqualTo(entry.getValue().toString());
        }
    }
}
