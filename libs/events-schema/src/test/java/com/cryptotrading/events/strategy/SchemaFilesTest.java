package com.cryptotrading.events.strategy;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Map;
import org.apache.avro.Schema;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.json.JsonMapper;

/** Same check as the market data events: each .avsc file is exactly its generated class's schema. */
class SchemaFilesTest {

    static final Path DIR = Path.of("src/main/avro/strategy");

    static final Map<String, Schema> CLASSES = Map.of("StrategySignal.avsc", StrategySignal.getClassSchema());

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
            String compactFile =
                    json.readTree(Files.readString(DIR.resolve(entry.getKey()))).toString();
            assertThat(compactFile)
                    .as(entry.getKey())
                    .isEqualTo(entry.getValue().toString());
        }
    }
}
