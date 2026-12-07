package com.cryptotrading.marketdata.service.impl;

import com.cryptotrading.alpaca.model.Symbol;
import com.cryptotrading.alpaca.model.trading.Asset;
import com.cryptotrading.common.core.money.Decimals;
import com.cryptotrading.marketdata.client.AlpacaAssetClient;
import com.cryptotrading.marketdata.config.MarketDataProperties;
import com.cryptotrading.marketdata.converter.AssetConverter;
import com.cryptotrading.marketdata.mapper.AssetMetaMapper;
import com.cryptotrading.marketdata.model.dto.AssetResponse;
import com.cryptotrading.marketdata.model.dto.AssetSyncResult;
import com.cryptotrading.marketdata.model.entity.AssetMeta;
import com.cryptotrading.marketdata.model.enums.AssetStatus;
import com.cryptotrading.marketdata.service.AssetService;
import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.function.Function;
import java.util.stream.Collectors;
import org.jspecify.annotations.Nullable;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

@Service
public class AssetServiceImpl implements AssetService {

    private static final Logger log = LoggerFactory.getLogger(AssetServiceImpl.class);

    /** User accounts hold USD (design.md 3.1): only USD pairs are kept. */
    static final String QUOTE_ASSET = "USD";

    private final AlpacaAssetClient alpaca;
    private final AssetMetaMapper mapper;
    private final AssetCache cache;
    private final AssetConverter converter;
    private final MarketDataProperties properties;
    private final TransactionTemplate transaction;

    public AssetServiceImpl(
            AlpacaAssetClient alpaca,
            AssetMetaMapper mapper,
            AssetCache cache,
            AssetConverter converter,
            MarketDataProperties properties,
            PlatformTransactionManager transactionManager) {
        this.alpaca = alpaca;
        this.mapper = mapper;
        this.cache = cache;
        this.converter = converter;
        this.properties = properties;
        this.transaction = new TransactionTemplate(transactionManager);
    }

    @Override
    public List<AssetResponse> listSubscribed() {
        return properties.getSubscriptions().stream()
                .map(cache::get)
                .flatMap(Optional::stream)
                .toList();
    }

    @Override
    public Optional<AssetResponse> find(String symbol) {
        return cache.get(symbol);
    }

    @Override
    public AssetSyncResult syncFromAlpaca() {
        // The Alpaca call stays outside the database transaction.
        Map<String, AssetMeta> wanted = toRows(alpaca.listActiveCrypto());
        AssetSyncResult result = Objects.requireNonNull(transaction.execute(status -> apply(wanted)));
        // After the commit, so that no instance reloads the old rows. The hash first: an instance or service
        // that drops a pair on the invalidation then reads the new rules.
        publishAll();
        cache.invalidate(result.changedSymbols());
        log.info(
                "Asset sync: {} USD pairs from Alpaca, {} inserted, {} updated, {} deactivated",
                result.received(),
                result.inserted(),
                result.updated(),
                result.deactivated());
        return result;
    }

    @Override
    public void publishAll() {
        cache.publishAll(
                mapper.selectList(null).stream().map(converter::toResponse).toList());
    }

    @Override
    public void evictLocal(Collection<String> symbols) {
        cache.evictLocal(symbols);
    }

    private AssetSyncResult apply(Map<String, AssetMeta> wanted) {
        Map<String, AssetMeta> existing = mapper.selectList(null).stream()
                .collect(Collectors.toMap(row -> Objects.requireNonNull(row.getSymbol()), Function.identity()));
        List<String> changed = new ArrayList<>();
        int inserted = 0;
        int updated = 0;
        int deactivated = 0;
        for (AssetMeta row : wanted.values()) {
            String symbol = Objects.requireNonNull(row.getSymbol());
            AssetMeta current = existing.get(symbol);
            if (current == null) {
                mapper.insert(row);
                inserted++;
                changed.add(symbol);
            } else if (copyIfDifferent(row, current)) {
                update(current);
                updated++;
                changed.add(symbol);
            }
        }
        for (AssetMeta current : existing.values()) {
            if (!wanted.containsKey(current.getSymbol()) && current.getStatus() == AssetStatus.ACTIVE) {
                current.setStatus(AssetStatus.INACTIVE);
                update(current);
                deactivated++;
                changed.add(Objects.requireNonNull(current.getSymbol()));
            }
        }
        return new AssetSyncResult(wanted.size(), inserted, updated, deactivated, List.copyOf(changed));
    }

    private void update(AssetMeta row) {
        if (mapper.updateById(row) == 0) {
            // Only one instance syncs (ShedLock); a lost update means something else wrote the row.
            throw new IllegalStateException("asset_meta " + row.getSymbol() + " was changed during the sync");
        }
    }

    /** USD pairs with complete precision rules, keyed by symbol. */
    private Map<String, AssetMeta> toRows(List<Asset> assets) {
        Map<String, AssetMeta> rows = new LinkedHashMap<>();
        BigDecimal minOrderNotional = properties.getAssets().getMinOrderNotional();
        for (Asset asset : assets) {
            if (!isUsdPair(asset.symbol())) {
                continue;
            }
            BigDecimal minOrderSize = asset.minOrderSize();
            BigDecimal qtyIncrement = asset.minTradeIncrement();
            BigDecimal priceIncrement = asset.priceIncrement();
            if (minOrderSize == null || qtyIncrement == null || priceIncrement == null) {
                log.warn("Skipping {}: Alpaca sent no precision rules", asset.symbol());
                continue;
            }
            AssetMeta row = new AssetMeta();
            row.setSymbol(asset.symbol());
            row.setStatus(
                    "active".equals(asset.status()) && asset.tradable() ? AssetStatus.ACTIVE : AssetStatus.INACTIVE);
            row.setMinOrderSize(minOrderSize);
            row.setQtyIncrement(qtyIncrement);
            row.setPriceIncrement(priceIncrement);
            row.setMinOrderNotional(minOrderNotional);
            rows.put(asset.symbol(), row);
        }
        return rows;
    }

    private static boolean isUsdPair(String symbol) {
        try {
            return QUOTE_ASSET.equals(Symbol.parse(symbol).quote());
        } catch (IllegalArgumentException e) {
            log.warn("Skipping asset with an unexpected symbol {}", symbol);
            return false;
        }
    }

    /** Copies the rules of {@code wanted} into {@code current}; returns whether anything changed. */
    private static boolean copyIfDifferent(AssetMeta wanted, AssetMeta current) {
        boolean changed = wanted.getStatus() != current.getStatus()
                || differs(wanted.getMinOrderSize(), current.getMinOrderSize())
                || differs(wanted.getQtyIncrement(), current.getQtyIncrement())
                || differs(wanted.getPriceIncrement(), current.getPriceIncrement())
                || differs(wanted.getMinOrderNotional(), current.getMinOrderNotional());
        if (changed) {
            current.setStatus(wanted.getStatus());
            current.setMinOrderSize(wanted.getMinOrderSize());
            current.setQtyIncrement(wanted.getQtyIncrement());
            current.setPriceIncrement(wanted.getPriceIncrement());
            current.setMinOrderNotional(wanted.getMinOrderNotional());
        }
        return changed;
    }

    private static boolean differs(@Nullable BigDecimal a, @Nullable BigDecimal b) {
        if (a == null || b == null) {
            return a != null || b != null;
        }
        return !Decimals.eq(a, b);
    }
}
