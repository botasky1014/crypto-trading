<script setup lang="ts">
import { computed } from 'vue'
import { useRoute, useRouter } from 'vue-router'

import { useAssetsQuery, useSnapshotQuery } from '@/modules/market/api/market'
import { useOrderUpdates } from '@/modules/orders/api/orderUpdates'
import OpenOrders from '@/modules/orders/components/OpenOrders.vue'
import ErrorAlert from '@/shared/components/ErrorAlert.vue'
import { Card, CardContent, CardHeader, CardTitle } from '@/shared/components/ui/card'
import {
  type BookData,
  type TickerData,
  useMarketChannel,
} from '@/shared/composables/useMarketStream'
import { priceDigits, sizeDigits } from '@/shared/utils/decimal'

import CandleChart from '../components/CandleChart.vue'
import DepthChart from '../components/DepthChart.vue'
import OrderBook from '../components/OrderBook.vue'
import OrderPanel from '../components/OrderPanel.vue'
import RecentTrades from '../components/RecentTrades.vue'
import TimeframeTabs from '../components/TimeframeTabs.vue'
import TradeHeader from '../components/TradeHeader.vue'
import { fromPathSymbol, isTimeframe, type Timeframe } from '../types'
import { depth } from '../utils/depth'

/**
 * Trade page (design.md 12.1): candles, order book with depth chart and the latest trades, all
 * live (P3-T10); the order panel and the open orders with cancel (P5-T09). `/trade/BTC-USD?tf=5m`.
 */
const route = useRoute()
const router = useRouter()

const symbol = computed(() => fromPathSymbol(String(route.params.symbol ?? '')))
const timeframe = computed<Timeframe>(() => (isTimeframe(route.query.tf) ? route.query.tf : '1m'))

function setTimeframe(value: Timeframe) {
  void router.replace({ query: { ...route.query, tf: value } })
}

const assets = useAssetsQuery()
const asset = computed(() => assets.data.value?.find((a) => a.symbol === symbol.value))
const unknown = computed(() => assets.data.value !== undefined && asset.value === undefined)

const snapshot = useSnapshotQuery(symbol)
const ticker = useMarketChannel<TickerData>(() => (asset.value ? `ticker:${symbol.value}` : null))
const book = useMarketChannel<BookData>(() => (asset.value ? `book:${symbol.value}` : null))

const price = computed(() => ticker.value?.p ?? snapshot.data.value?.price ?? null)
const change = computed(() =>
  ticker.value ? ticker.value.chg24h : (snapshot.data.value?.changePercent24h ?? null),
)

const digits = computed(() => {
  const reference = snapshot.data.value?.open24h ?? snapshot.data.value?.price ?? price.value
  return reference && asset.value ? priceDigits(reference, asset.value.priceIncrement) : 2
})
const quantityDigits = computed(() => (asset.value ? sizeDigits(asset.value.qtyIncrement) : 8))

useOrderUpdates()

/** Best ask / bid for the order panel's estimates: pushed book, else the snapshot's. */
const bestAsk = computed(
  () => book.value?.asks[0]?.[0] ?? snapshot.data.value?.asks[0]?.price ?? null,
)
const bestBid = computed(
  () => book.value?.bids[0]?.[0] ?? snapshot.data.value?.bids[0]?.price ?? null,
)

/** Pushed book, else the snapshot's until the first push. */
const levels = computed(() => {
  if (book.value) return depth(book.value.bids, book.value.asks)
  const data = snapshot.data.value
  return depth(
    (data?.bids ?? []).map((level): [string, string] => [level.price, level.size]),
    (data?.asks ?? []).map((level): [string, string] => [level.price, level.size]),
  )
})
</script>

<template>
  <div class="space-y-6">
    <ErrorAlert v-if="assets.error.value" :error="assets.error.value" :retry="assets.refetch" />
    <Card v-else-if="unknown">
      <CardContent class="py-12 text-center text-muted-foreground" data-testid="unknown-pair">
        {{ $t('trade.unknownPair', { symbol }) }}
      </CardContent>
    </Card>
    <template v-else-if="asset">
      <TradeHeader :symbol="symbol" :price="price" :change="change" :price-digits="digits" />

      <div class="grid gap-6 lg:grid-cols-12">
        <Card class="gap-3 overflow-hidden pb-2 lg:col-span-8">
          <CardHeader class="flex flex-row items-center justify-between">
            <CardTitle>{{ $t('trade.chart.title') }}</CardTitle>
            <TimeframeTabs :model-value="timeframe" @update:model-value="setTimeframe" />
          </CardHeader>
          <CandleChart
            :key="`${symbol}-${timeframe}`"
            :symbol="symbol"
            :timeframe="timeframe"
            :price-digits="digits"
          />
        </Card>

        <Card class="gap-2 overflow-hidden pb-2 lg:col-span-4 lg:row-span-2">
          <CardHeader>
            <CardTitle>{{ $t('trade.book.title') }}</CardTitle>
          </CardHeader>
          <OrderBook
            :depth="levels"
            :price-digits="digits"
            :size-digits="quantityDigits"
            :last-price="price"
          />
        </Card>

        <Card class="gap-2 lg:col-span-4">
          <CardHeader>
            <CardTitle>{{ $t('trade.book.depthChart') }}</CardTitle>
          </CardHeader>
          <CardContent class="px-2">
            <DepthChart :depth="levels" />
          </CardContent>
        </Card>

        <Card class="gap-2 overflow-hidden pb-2 lg:col-span-4">
          <CardHeader>
            <CardTitle>{{ $t('trade.trades.title') }}</CardTitle>
          </CardHeader>
          <div class="max-h-64 overflow-y-auto">
            <RecentTrades
              :key="symbol"
              :symbol="symbol"
              :price-digits="digits"
              :size-digits="quantityDigits"
            />
          </div>
        </Card>

        <Card class="gap-3 lg:col-span-4" data-testid="order-panel">
          <CardHeader>
            <CardTitle>{{ $t('trade.orderPanel.title') }}</CardTitle>
          </CardHeader>
          <CardContent>
            <OrderPanel
              :symbol="symbol"
              :asset="asset"
              :best-ask="bestAsk"
              :best-bid="bestBid"
              :last-price="price"
              :price-digits="digits"
            />
          </CardContent>
        </Card>

        <Card class="gap-3 overflow-hidden lg:col-span-8" data-testid="open-orders-card">
          <CardHeader class="flex flex-row items-center justify-between">
            <CardTitle>{{ $t('orders.open.title') }}</CardTitle>
            <RouterLink :to="{ name: 'orders' }" class="text-sm text-primary hover:underline">{{
              $t('orders.open.history')
            }}</RouterLink>
          </CardHeader>
          <CardContent class="overflow-x-auto">
            <OpenOrders />
          </CardContent>
        </Card>
      </div>
    </template>
  </div>
</template>
