<script setup lang="ts">
import { LineChart } from 'echarts/charts'
import { GridComponent, TooltipComponent } from 'echarts/components'
import * as echarts from 'echarts/core'
import { CanvasRenderer } from 'echarts/renderers'
import { onBeforeUnmount, onMounted, useTemplateRef, watch } from 'vue'
import { useI18n } from 'vue-i18n'

import { usePreferencesStore } from '@/shared/stores/preferences'
import { cssColor } from '@/shared/utils/cssColor'

import { type Depth, depthSeries } from '../utils/depth'

echarts.use([LineChart, GridComponent, TooltipComponent, CanvasRenderer])

/**
 * Depth chart (design.md 12.1): cumulative size of both sides by price, from the same totals as
 * the order book table. Bids in the rising color, asks in the falling color.
 */
const props = defineProps<{ depth: Depth }>()

const { t } = useI18n()
const preferences = usePreferencesStore()
const container = useTemplateRef<HTMLDivElement>('container')
let chart: echarts.ECharts | null = null
let resize: ResizeObserver | null = null

function render() {
  if (!chart) return
  const { bids, asks } = depthSeries(props.depth)
  const up = cssColor('--up')
  const down = cssColor('--down')
  const muted = cssColor('--muted-foreground')
  const grid = cssColor('--border')
  chart.setOption({
    animation: false,
    grid: { left: 8, right: 8, top: 12, bottom: 8, containLabel: true },
    tooltip: { trigger: 'axis' },
    xAxis: {
      type: 'value',
      scale: true,
      axisLabel: { color: muted },
      axisLine: { lineStyle: { color: grid } },
      splitLine: { show: false },
    },
    yAxis: {
      type: 'value',
      axisLabel: { color: muted },
      splitLine: { lineStyle: { color: grid } },
    },
    series: [
      {
        name: t('trade.book.bids'),
        type: 'line',
        step: 'start',
        symbol: 'none',
        data: bids,
        lineStyle: { color: up, width: 1.5 },
        areaStyle: { color: cssColor('--up', 0.2) },
      },
      {
        name: t('trade.book.asks'),
        type: 'line',
        step: 'end',
        symbol: 'none',
        data: asks,
        lineStyle: { color: down, width: 1.5 },
        areaStyle: { color: cssColor('--down', 0.2) },
      },
    ],
  })
}

onMounted(() => {
  chart = echarts.init(container.value!, undefined, { renderer: 'canvas' })
  render()
  resize = new ResizeObserver(() => chart?.resize())
  resize.observe(container.value!)
})

onBeforeUnmount(() => {
  resize?.disconnect()
  chart?.dispose()
  chart = null
})

watch(() => props.depth, render)
watch(
  () => [preferences.dark, preferences.preferences.priceColor, preferences.locale],
  () => requestAnimationFrame(render),
  { flush: 'post' },
)
</script>

<template>
  <div
    ref="container"
    class="h-56 w-full"
    role="img"
    :aria-label="$t('trade.book.depthChart')"
    data-testid="depth-chart"
  />
</template>
