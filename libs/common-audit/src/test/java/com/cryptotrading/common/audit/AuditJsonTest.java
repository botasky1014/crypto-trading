package com.cryptotrading.common.audit;

import static org.assertj.core.api.Assertions.assertThat;

import java.math.BigDecimal;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

class AuditJsonTest {

    static final JsonMapper BASE = JsonMapper.builder().build();

    final AuditJson json = new AuditJson(BASE);

    record Connection(String keyId, String secretKey, String note) {}

    record Account(
            String userId,
            BigDecimal balance,
            String apiSecret,
            String accessToken,
            String password,
            @AuditMasked String internalNote,
            Connection connection,
            Connection credentials,
            List<Map<String, Object>> items) {}

    @Test
    void secretsAndMaskedPropertiesAreLeftOutAtAnyDepth() {
        Account account = new Account(
                "u-1",
                new BigDecimal("0.000000000000000001"),
                "s3cr3t",
                "eyJ...",
                "hunter2",
                "do not record",
                new Connection("AK123", "SK456", "kept"),
                new Connection("AK789", "SK000", "whole object left out"),
                List.of(Map.of("asset", "BTC", "client_secret", "x", "refreshToken", "y")));

        JsonNode tree = BASE.readTree(json.write(account));

        assertThat(tree.propertyNames()).containsExactlyInAnyOrder("userId", "balance", "connection", "items");
        assertThat(tree.get("connection").propertyNames()).containsExactly("note");
        assertThat(tree.get("items").get(0).propertyNames()).containsExactly("asset");
        assertThat(json.write(account))
                .doesNotContain("s3cr3t", "eyJ", "hunter2", "do not record", "AK123", "SK456", "AK789", "whole object")
                .contains("0.000000000000000001");
    }

    @Test
    void maskedOnlyAffectsAuditSnapshots() {
        Account account = new Account(
                "u-1",
                BigDecimal.ONE,
                "s",
                "t",
                "p",
                "note",
                new Connection("k", "s", "n"),
                new Connection("k", "s", "n"),
                List.of());
        assertThat(BASE.writeValueAsString(account)).contains("internalNote");
    }

    @Test
    void nullSnapshotIsNull() {
        assertThat(json.write(null)).isNull();
    }

    @Test
    void amountsAreFieldsNotSecrets() {
        assertThat(AuditJson.SECRET_NAME.matcher("amount").matches()).isFalse();
        assertThat(AuditJson.SECRET_NAME.matcher("idempotencyKey").matches()).isFalse();
        assertThat(AuditJson.SECRET_NAME.matcher("ALPACA_KEY_ID").matches()).isTrue();
        assertThat(AuditJson.SECRET_NAME.matcher("ciphertext").matches()).isTrue();
    }
}
