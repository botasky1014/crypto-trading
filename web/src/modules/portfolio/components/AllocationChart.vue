<script setup lang="ts">
import { PieChart } from 'echarts/charts'
import { TooltipComponent } from 'echarts/components'
import * as echarts from 'echarts/core'
import { CanvasRenderer } from 'echarts/renderers'
import { computed, onBeforeUnmount, onMounted, useTemplateRef, watch } from 'vue'
import { useI18n } from 'vue-i18n'

import { USD_DIGITS } from '@/shared/composables/useAssetDigits'
import { usePreferencesStore } from '@/shared/stores/preferences'
import { cssColor } from '@/shared/utils/cssColor'
import { formatDecimal } from '@/shared/utils/decimal'

import type { Portfolio } from '../api/portfolio'
import { allocation, type Slice } from '../utils/valuation'

echarts.use([PieChart, TooltipComponent, CanvasRenderer])

/** Asset allocation (design.md 12.1): a donut of the holdings' USD values, with a legend. */
const props = defineProps<{ portfolio: Portfolio }>()

const { t, locale } = useI18n()
const preferences = usePreferencesStore()
const container = useTemplateRef<HTMLDivElement>('container')
let chart: echarts.ECharts | null = null
let resize: ResizeObserver | null = null

/** The slices with their color token; `other` last in the neutral color. */
const items = computed(() => {
  const { slices, other } = allocation(props.portfolio)
  const colored = slices.map((slice, index) => ({
    slice,
    color: `--chart-${index + 1}`,
    name: slice.asset,
  }))
  if (other)
    colored.push({ slice: other, color: '--chart-6', name: t('portfolio.allocation.other') })
  return colored
})

function percent(slice: Slice): string {
  return new Intl.NumberFormat(locale.value, {
    style: 'percent',
    minimumFractionDigits: 2,
    maximumFractionDigits: 2,
  }).format(slice.share as unknown as number)
}

function usd(value: string): string {
  return formatDecimal(value, USD_DIGITS, locale.value)
}

function render() {
  if (!chart) return
  chart.setOption(
    {
      animation: false,
      tooltip: {
        trigger: 'item',
        formatter: (params: { dataIndex: number }) => {
          const item = items.value[params.dataIndex]
          return item ? `${item.name}: ${usd(item.slice.value)} USD (${percent(item.slice)})` : ''
        },
      },
      series: [
        {
          type: 'pie',
          radius: ['58%', '85%'],
          avoidLabelOverlap: true,
          label: { show: false },
          itemStyle: { borderColor: cssColor('--card'), borderWidth: 2 },
          data: items.value.map((item) => ({
            name: item.name,
            value: Number(item.slice.value),
            itemStyle: { color: cssColor(item.color) },
          })),
        },
      ],
    },
    { notMerge: true },
  )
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

watch(items, render)
watch(
  () => [preferences.dark, preferences.locale],
  () => requestAnimationFrame(render),
  { flush: 'post' },
)
</script>

<template>
  <div class="flex flex-col items-center gap-4 sm:flex-row">
    <div
      ref="container"
      class="h-48 w-48 shrink-0"
      role="img"
      :aria-label="$t('portfolio.allocation.chart')"
      data-testid="allocation-chart"
    />
    <ul class="w-full space-y-2 text-sm" data-testid="allocation-legend">
      <li
        v-for="item in items"
        :key="item.name"
        class="flex items-center gap-2"
        :data-slice="item.slice.asset || 'other'"
      >
        <span
          class="size-2.5 shrink-0 rounded-full"
          :style="{ backgroundColor: `var(${item.color})` }"
          aria-hidden="true"
        />
        <span class="font-medium">{{ item.name }}</span>
        <span class="ml-auto tabular-nums text-muted-foreground" data-testid="share">{{
          percent(item.slice)
        }}</span>
      </li>
    </ul>
  </div>
</template>
