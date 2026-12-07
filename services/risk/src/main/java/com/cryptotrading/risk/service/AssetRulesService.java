package com.cryptotrading.risk.service;

import com.cryptotrading.risk.model.dto.AssetRules;
import java.util.Collection;
import java.util.Optional;

/** Trading pair rules published by market-data (Redis {@code md:assets}), cached locally. */
public interface AssetRulesService {

    /** The pair's rules, or empty when market-data does not know the pair. */
    Optional<AssetRules> find(String symbol);

    /** Drops the symbols from the local cache (on {@code md:assets:invalidate}). */
    void evict(Collection<String> symbols);
}
