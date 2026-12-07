<script setup lang="ts">
/*
 * TradingView Lightweight Charts(TM)
 * Copyright (c) 2023 TradingView, Inc. https://www.tradingview.com/
 * Licensed under the Apache License, Version 2.0. The attribution logo on the chart links to
 * https://www.tradingview.com/ as the licence requires; keep it on (layout.attributionLogo).
 */
import {
  CandlestickSeries,
  createChart,
  HistogramSeries,
  type IChartApi,
  type ISeriesApi,
  type Time,
  type UTCTimestamp,
} from 'lightweight-charts'
import { onBeforeUnmount, onMounted, useTemplateRef, watch } from 'vue'

import ErrorAlert from '@/shared/components/ErrorAlert.vue'
import { Skeleton } from '@/shared/components/ui/skeleton'
import {
  type BarData,
  type TickerData,
  useMarketChannel,
} from '@/shared/composables/useMarketStream'
import { usePreferencesStore } from '@/shared/stores/preferences'
import { cssColor } from '@/shared/utils/cssColor'

import { useBarsQuery } from '../api/trade'
import { barsChannel, type Timeframe } from '../types'
import { type Candle, type CandleChange, CandleModel } from '../utils/candles'
import { crosshairLabel, tickLabel } from '../utils/chartTime'

/**
 * Candles of one pair and timeframe: history from the REST API, then pushed bars and ticker prices
 * (design.md 12.1). Mounted again for another pair or timeframe.
 */
const props = defineProps<{ symbol: string; timeframe: Timeframe; priceDigits: number }>()

const container = useTemplateRef<HTMLDivElement>('container')
const preferences = usePreferencesStore()
const history = useBarsQuery(
  () => props.symbol,
  () => props.timeframe,
)
const bar = useMarketChannel<BarData>(() => barsChannel(props.symbol, props.timeframe))
const ticker = useMarketChannel<TickerData>(() => `ticker:${props.symbol}`)

const model = new CandleModel(props.timeframe)
const daily = props.timeframe === '1d'
let chart: IChartApi | null = null
let candles: ISeriesApi<'Candlestick'> | null = null
let volumes: ISeriesApi<'Histogram'> | null = null

function candleData(candle: Candle) {
  return {
    time: candle.time as UTCTimestamp,
    open: candle.open,
    high: candle.high,
    low: candle.low,
    close: candle.close,
  }
}

function volumeData(candle: Candle) {
  return {
    time: candle.time as UTCTimestamp,
    value: candle.volume,
    color: cssColor(candle.close >= candle.open ? '--up' : '--down', 0.35),
  }
}

function drawAll() {
  candles?.setData(model.all().map(candleData))
  volumes?.setData(model.all().map(volumeData))
}

function draw(change: CandleChange) {
  if (change.type === 'reset') drawAll()
  if (change.type === 'last' || change.type === 'historical') {
    const historical = change.type === 'historical'
    candles?.update(candleData(change.candle), historical)
    volumes?.update(volumeData(change.candle), historical)
  }
}

/** Colors from the design tokens; again when the theme or the rising color changes. */
function applyTheme() {
  if (!chart || !candles) return
  const up = cssColor('--up')
  const down = cssColor('--down')
  chart.applyOptions({
    layout: {
      background: { color: 'transparent' },
      textColor: cssColor('--muted-foreground'),
      fontFamily: getComputedStyle(document.body).fontFamily,
      attributionLogo: true,
    },
    grid: {
      vertLines: { color: cssColor('--border') },
      horzLines: { color: cssColor('--border') },
    },
    rightPriceScale: { borderColor: cssColor('--border') },
    timeScale: { borderColor: cssColor('--border') },
  })
  candles.applyOptions({
    upColor: up,
    downColor: down,
    borderUpColor: up,
    borderDownColor: down,
    wickUpColor: up,
    wickDownColor: down,
  })
  if (model.isReady()) volumes?.setData(model.all().map(volumeData))
}

onMounted(() => {
  chart = createChart(container.value!, {
    autoSize: true,
    layout: { attributionLogo: true },
    timeScale: {
      timeVisible: !daily,
      secondsVisible: false,
      tickMarkFormatter: (time: Time, type: number) =>
        tickLabel(time as number, type, preferences.locale, daily),
    },
    localization: {
      locale: preferences.locale,
      timeFormatter: (time: Time) => crosshairLabel(time as number, preferences.locale, daily),
    },
  })
  candles = chart.addSeries(CandlestickSeries, {
    priceFormat: {
      type: 'price',
      precision: props.priceDigits,
      minMove: 10 ** -props.priceDigits,
    },
  })
  volumes = chart.addSeries(HistogramSeries, {
    priceFormat: { type: 'volume' },
    priceScaleId: 'volume',
    lastValueVisible: false,
    priceLineVisible: false,
  })
  chart.priceScale('volume').applyOptions({ scaleMargins: { top: 0.8, bottom: 0 } })
  applyTheme()
})

onBeforeUnmount(() => {
  chart?.remove()
  chart = null
  candles = null
  volumes = null
})

// History first; the bar that arrived meanwhile (the stream sends the latest on subscribe) after it.
watch(
  () => history.data.value,
  (bars) => {
    if (!bars) return
    model.reset(
      bars.map((b) => ({
        time: Date.parse(b.time) / 1000,
        open: Number(b.open),
        high: Number(b.high),
        low: Number(b.low),
        close: Number(b.close),
        volume: Number(b.volume),
      })),
    )
    drawAll()
    if (bar.value) draw(model.applyBar(bar.value))
    chart?.timeScale().scrollToRealTime()
  },
  { immediate: true, flush: 'post' },
)

watch(bar, (value) => {
  if (value) draw(model.applyBar(value))
})

watch(ticker, (value) => {
  if (value) draw(model.applyTick(value.p, value.ts))
})

watch(
  () => [preferences.dark, preferences.preferences.priceColor],
  // After useApplyPreferences has switched the classes on <html>.
  () => requestAnimationFrame(applyTheme),
  { flush: 'post' },
)
</script>

<template>
  <div class="relative h-[420px] w-full">
    <div ref="container" class="h-full w-full" data-testid="candle-chart" />
    <div
      v-if="history.isPending.value"
      class="absolute inset-0 flex items-center justify-center bg-card"
    >
      <Skeleton class="h-full w-full" />
    </div>
    <div v-else-if="history.error.value" class="absolute inset-x-4 top-4">
      <ErrorAlert :error="history.error.value" :retry="history.refetch" />
    </div>
  </div>
</template>
