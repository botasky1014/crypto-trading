package com.cryptotrading.marketdata.service.impl;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.assertj.core.api.Assertions.tuple;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.BDDMockito.given;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;

import com.cryptotrading.alpaca.model.trading.Asset;
import com.cryptotrading.marketdata.client.AlpacaAssetClient;
import com.cryptotrading.marketdata.config.MarketDataProperties;
import com.cryptotrading.marketdata.converter.AssetConverterImpl;
import com.cryptotrading.marketdata.mapper.AssetMetaMapper;
import com.cryptotrading.marketdata.model.dto.AssetResponse;
import com.cryptotrading.marketdata.model.dto.AssetSyncResult;
import com.cryptotrading.marketdata.model.entity.AssetMeta;
import com.cryptotrading.marketdata.model.enums.AssetStatus;
import java.math.BigDecimal;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.mockito.InOrder;
import org.springframework.transaction.PlatformTransactionManager;

class AssetServiceImplTest {

    final AlpacaAssetClient alpaca = mock(AlpacaAssetClient.class);
    final AssetMetaMapper mapper = mock(AssetMetaMapper.class);
    final AssetCache cache = mock(AssetCache.class);
    final MarketDataProperties properties = new MarketDataProperties();
    final AssetServiceImpl service = new AssetServiceImpl(
            alpaca, mapper, cache, new AssetConverterImpl(), properties, mock(PlatformTransactionManager.class));

    final List<AssetMeta> stored = new ArrayList<>();

    @BeforeEach
    void setUp() {
        given(mapper.selectList(null)).willReturn(stored);
        given(mapper.updateById(any(AssetMeta.class))).willReturn(1);
    }

    static Asset asset(String symbol, String status, boolean tradable, @Nullable String minOrderSize) {
        return new Asset(
                "id-" + symbol,
                "crypto",
                "CRYPTO",
                symbol,
                symbol,
                status,
                tradable,
                true,
                minOrderSize == null ? null : new BigDecimal(minOrderSize),
                new BigDecimal("0.000000001"),
                new BigDecimal("0.000000001"));
    }

    static AssetMeta row(String symbol, AssetStatus status, String minOrderSize) {
        AssetMeta row = new AssetMeta();
        row.setSymbol(symbol);
        row.setStatus(status);
        row.setMinOrderSize(new BigDecimal(minOrderSize));
        // Same values as Alpaca, written with another scale: not a change.
        row.setQtyIncrement(new BigDecimal("0.000000001000000000"));
        row.setPriceIncrement(new BigDecimal("0.000000001000000000"));
        row.setMinOrderNotional(new BigDecimal("10.000000000000000000"));
        row.setVersion(0L);
        return row;
    }

    @Test
    void newUsdPairsAreInsertedOthersSkipped() {
        given(alpaca.listActiveCrypto())
                .willReturn(List.of(
                        asset("BTC/USD", "active", true, "0.000022899"),
                        asset("BTC/USDT", "active", true, "0.0001"),
                        asset("ETH/BTC", "active", true, "0.001"),
                        asset("SOL/USD", "active", true, null),
                        asset("NOT-A-PAIR", "active", true, "1"),
                        asset("DOGE/USD", "active", false, "22.940515243")));

        AssetSyncResult result = service.syncFromAlpaca();

        ArgumentCaptor<AssetMeta> inserted = ArgumentCaptor.forClass(AssetMeta.class);
        verify(mapper, times(2)).insert(inserted.capture());
        assertThat(inserted.getAllValues())
                .extracting(AssetMeta::getSymbol, AssetMeta::getStatus)
                .containsExactly(tuple("BTC/USD", AssetStatus.ACTIVE), tuple("DOGE/USD", AssetStatus.INACTIVE));
        AssetMeta btc = inserted.getAllValues().getFirst();
        assertThat(btc.getMinOrderSize()).isEqualByComparingTo("0.000022899");
        assertThat(btc.getQtyIncrement()).isEqualByComparingTo("0.000000001");
        assertThat(btc.getPriceIncrement()).isEqualByComparingTo("0.000000001");
        assertThat(btc.getMinOrderNotional()).isEqualByComparingTo("10");
        assertThat(result.received()).isEqualTo(2);
        assertThat(result.inserted()).isEqualTo(2);
        // The hash risk reads is rewritten before the changed pairs are invalidated.
        InOrder order = inOrder(cache);
        order.verify(cache).publishAll(any());
        order.verify(cache).invalidate(List.of("BTC/USD", "DOGE/USD"));
    }

    @Test
    void unchangedRulesWriteNothingAndInvalidateNothing() {
        stored.add(row("BTC/USD", AssetStatus.ACTIVE, "0.000022899"));
        given(alpaca.listActiveCrypto()).willReturn(List.of(asset("BTC/USD", "active", true, "0.0000228990")));

        AssetSyncResult result = service.syncFromAlpaca();

        assertThat(result.changedSymbols()).isEmpty();
        verify(mapper, never()).insert(any(AssetMeta.class));
        verify(mapper, never()).updateById(any(AssetMeta.class));
        verify(cache).invalidate(List.of());
    }

    @Test
    void changedRulesAreUpdatedAndUnlistedPairsDeactivated() {
        stored.add(row("BTC/USD", AssetStatus.ACTIVE, "0.000022899"));
        stored.add(row("LTC/USD", AssetStatus.ACTIVE, "0.030835646"));
        stored.add(row("OLD/USD", AssetStatus.INACTIVE, "1"));
        properties.getAssets().setMinOrderNotional(new BigDecimal("12"));
        given(alpaca.listActiveCrypto()).willReturn(List.of(asset("BTC/USD", "active", true, "0.000021")));

        AssetSyncResult result = service.syncFromAlpaca();

        assertThat(result.updated()).isEqualTo(1);
        assertThat(result.deactivated()).isEqualTo(1);
        assertThat(result.changedSymbols()).containsExactly("BTC/USD", "LTC/USD");
        assertThat(stored.getFirst().getMinOrderSize()).isEqualByComparingTo("0.000021");
        assertThat(stored.getFirst().getMinOrderNotional()).isEqualByComparingTo("12");
        assertThat(stored.get(1).getStatus()).isEqualTo(AssetStatus.INACTIVE);
        verify(cache).invalidate(List.of("BTC/USD", "LTC/USD"));
    }

    @Test
    void lostUpdateFailsTheSync() {
        stored.add(row("BTC/USD", AssetStatus.ACTIVE, "0.000022899"));
        given(alpaca.listActiveCrypto()).willReturn(List.of(asset("BTC/USD", "active", true, "0.000021")));
        given(mapper.updateById(any(AssetMeta.class))).willReturn(0);

        assertThatThrownBy(service::syncFromAlpaca)
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("BTC/USD");
        verify(cache, never()).invalidate(any());
    }

    @Test
    void subscribedPairsInConfiguredOrderUnknownLeftOut() {
        properties.setSubscriptions(List.of("ETH/USD", "BTC/USD", "XYZ/USD"));
        given(cache.get("ETH/USD")).willReturn(Optional.of(response("ETH/USD")));
        given(cache.get("BTC/USD")).willReturn(Optional.of(response("BTC/USD")));
        given(cache.get("XYZ/USD")).willReturn(Optional.empty());

        assertThat(service.listSubscribed()).extracting(AssetResponse::symbol).containsExactly("ETH/USD", "BTC/USD");
    }

    static AssetResponse response(String symbol) {
        return new AssetResponse(
                symbol,
                AssetStatus.ACTIVE,
                BigDecimal.ONE,
                BigDecimal.ONE,
                BigDecimal.ONE,
                BigDecimal.TEN,
                Instant.parse("2026-12-06T00:00:00Z"));
    }
}
