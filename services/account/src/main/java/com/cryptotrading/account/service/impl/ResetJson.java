package com.cryptotrading.account.service.impl;

import com.cryptotrading.api.ledger.BalanceResponse;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import tools.jackson.core.type.TypeReference;
import tools.jackson.databind.json.JsonMapper;

/** The JSON columns of {@code account_reset}. */
final class ResetJson {

    private static final JsonMapper JSON = JsonMapper.builder().build();

    private ResetJson() {}

    static String balances(List<BalanceResponse> balances) {
        return JSON.writeValueAsString(balances);
    }

    static List<BalanceResponse> balances(String json) {
        return JSON.readValue(json, new TypeReference<List<BalanceResponse>>() {});
    }

    /** Adds (or replaces) what a step did. */
    static String withResult(String results, String key, String result) {
        Map<String, String> map = new TreeMap<>(JSON.readValue(results, new TypeReference<Map<String, String>>() {}));
        map.put(key, result);
        return JSON.writeValueAsString(map);
    }
}
