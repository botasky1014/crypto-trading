<script setup lang="ts">
/*
 * TradingView Lightweight Charts(TM)
 * Copyright (c) 2023 TradingView, Inc. https://www.tradingview.com/
 * Licensed under the Apache License, Version 2.0. The attribution logo on the chart links to
 * https://www.tradingview.com/ as the licence requires; keep it on (layout.attributionLogo).
 */
import {
  AreaSeries,
  createChart,
  type IChartApi,
  type ISeriesApi,
  type Time,
  type UTCTimestamp,
} from 'lightweight-charts'
import { onBeforeUnmount, onMounted, useTemplateRef, watch } from 'vue'

import { crosshairLabel, tickLabel } from '@/modules/trade/utils/chartTime'
import { usePreferencesStore } from '@/shared/stores/preferences'
import { cssColor } from '@/shared/utils/cssColor'

import type { EquityCurve } from '../api/portfolio'
import { curvePoints } from '../utils/equity'

/**
 * Equity curve (design.md 12.1): the hourly snapshots of the range and, as its live end, the
 * current equity revalued at the latest prices.
 */
const props = defineProps<{ curve: EquityCurve; liveEquity: string | undefined }>()

const container = useTemplateRef<HTMLDivElement>('container')
const preferences = usePreferencesStore()
let chart: IChartApi | null = null
let area: ISeriesApi<'Area'> | null = null

function draw() {
  area?.setData(
    curvePoints(props.curve, props.liveEquity).map((point) => ({
      time: point.time as UTCTimestamp,
      value: point.value,
    })),
  )
  chart?.timeScale().fitContent()
}

/** Colors from the design tokens; again when the theme changes. */
function applyTheme() {
  if (!chart || !area) return
  chart.applyOptions({
    layout: {
      background: { color: 'transparent' },
      textColor: cssColor('--muted-foreground'),
      fontFamily: getComputedStyle(document.body).fontFamily,
      attributionLogo: true,
    },
    grid: {
      vertLines: { visible: false },
      horzLines: { color: cssColor('--border') },
    },
    rightPriceScale: { borderColor: cssColor('--border') },
    timeScale: { borderColor: cssColor('--border') },
  })
  area.applyOptions({
    lineColor: cssColor('--primary'),
    topColor: cssColor('--primary', 0.3),
    bottomColor: cssColor('--primary', 0.02),
  })
}

onMounted(() => {
  chart = createChart(container.value!, {
    autoSize: true,
    layout: { attributionLogo: true },
    handleScroll: false,
    handleScale: false,
    timeScale: {
      timeVisible: true,
      secondsVisible: false,
      tickMarkFormatter: (time: Time, type: number) =>
        tickLabel(time as number, type, preferences.locale, false),
    },
    localization: {
      locale: preferences.locale,
      timeFormatter: (time: Time) => crosshairLabel(time as number, preferences.locale, false),
    },
  })
  area = chart.addSeries(AreaSeries, {
    lineWidth: 2,
    priceFormat: { type: 'price', precision: 2, minMove: 0.01 },
  })
  applyTheme()
  draw()
})

onBeforeUnmount(() => {
  chart?.remove()
  chart = null
  area = null
})

watch(() => props.curve, draw)
watch(
  () => props.liveEquity,
  (equity) => {
    const last = curvePoints(props.curve, equity).at(-1)
    if (last) area?.update({ time: last.time as UTCTimestamp, value: last.value })
  },
)
watch(
  () => [preferences.dark, preferences.locale],
  () => requestAnimationFrame(applyTheme),
  { flush: 'post' },
)
</script>

<template>
  <div
    ref="container"
    class="h-64 w-full"
    role="img"
    :aria-label="$t('portfolio.equity.chart')"
    data-testid="equity-chart"
  />
</template>
