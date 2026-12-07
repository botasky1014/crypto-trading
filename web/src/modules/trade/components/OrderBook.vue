<script setup lang="ts">
import Decimal from 'decimal.js'
import { computed } from 'vue'
import { useI18n } from 'vue-i18n'

import { formatDecimal } from '@/shared/utils/decimal'

import type { Depth, DepthLevel } from '../utils/depth'

/**
 * Best 20 levels of each side (design.md 12.1): asks above (best ask next to the spread), bids
 * below. The bar behind a row is its running total relative to the larger side.
 */
const props = defineProps<{
  depth: Depth
  priceDigits: number
  sizeDigits: number
  lastPrice: string | null
}>()

const { locale } = useI18n()

const asks = computed(() => [...props.depth.asks].reverse())

const spread = computed(() => {
  const bestAsk = props.depth.asks[0]?.price
  const bestBid = props.depth.bids[0]?.price
  if (!bestAsk || !bestBid) return null
  return formatDecimal(
    new Decimal(bestAsk).minus(bestBid).toString(),
    props.priceDigits,
    locale.value,
  )
})

function share(level: DepthLevel): string {
  const max = new Decimal(props.depth.maxTotal)
  if (max.isZero()) return '0%'
  return `${new Decimal(level.total).div(max).times(100).toDecimalPlaces(2).toString()}%`
}

function price(value: string) {
  return formatDecimal(value, props.priceDigits, locale.value)
}

function size(value: string) {
  return formatDecimal(value, props.sizeDigits, locale.value)
}
</script>

<template>
  <table class="w-full text-xs tabular-nums" data-testid="order-book">
    <thead>
      <tr class="text-muted-foreground">
        <th scope="col" class="py-1.5 pl-4 text-left font-medium">{{ $t('trade.book.price') }}</th>
        <th scope="col" class="py-1.5 text-right font-medium">{{ $t('trade.book.size') }}</th>
        <th scope="col" class="py-1.5 pr-4 text-right font-medium">{{ $t('trade.book.total') }}</th>
      </tr>
    </thead>
    <tbody>
      <tr
        v-for="level in asks"
        :key="`a${level.price}`"
        data-side="ask"
        :style="{
          background: `linear-gradient(to left, color-mix(in oklch, var(--down) 14%, transparent) ${share(level)}, transparent ${share(level)})`,
        }"
      >
        <td class="py-0.5 pl-4 text-down">{{ price(level.price) }}</td>
        <td class="py-0.5 text-right">{{ size(level.size) }}</td>
        <td class="py-0.5 pr-4 text-right text-muted-foreground" data-testid="total">
          {{ size(level.total) }}
        </td>
      </tr>
      <tr class="border-y border-border">
        <td class="py-2 pl-4 text-sm font-semibold" data-testid="book-last-price">
          {{ lastPrice ? price(lastPrice) : $t('market.noValue') }}
        </td>
        <td colspan="2" class="py-2 pr-4 text-right text-muted-foreground">
          {{ $t('trade.book.spread') }}
          <span data-testid="spread">{{ spread ?? $t('market.noValue') }}</span>
        </td>
      </tr>
      <tr
        v-for="level in depth.bids"
        :key="`b${level.price}`"
        data-side="bid"
        :style="{
          background: `linear-gradient(to left, color-mix(in oklch, var(--up) 14%, transparent) ${share(level)}, transparent ${share(level)})`,
        }"
      >
        <td class="py-0.5 pl-4 text-up">{{ price(level.price) }}</td>
        <td class="py-0.5 text-right">{{ size(level.size) }}</td>
        <td class="py-0.5 pr-4 text-right text-muted-foreground" data-testid="total">
          {{ size(level.total) }}
        </td>
      </tr>
    </tbody>
  </table>
</template>
