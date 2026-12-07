<script setup lang="ts">
import { computed } from 'vue'
import { useI18n } from 'vue-i18n'
import { useRouter } from 'vue-router'

import { Skeleton } from '@/shared/components/ui/skeleton'
import { type TickerData, useMarketChannel } from '@/shared/composables/useMarketStream'
import { cn } from '@/shared/utils/cn'
import { direction, formatDecimal, formatPercentChange, priceDigits } from '@/shared/utils/decimal'

import { useSnapshotQuery, useSparklineQuery } from '../api/market'
import SparkLine from './SparkLine.vue'
import { type Asset, toPathSymbol } from '../types'

/** One pair: the snapshot first, then every pushed ticker (design.md 12.1). */
const props = defineProps<{ asset: Asset }>()

const { locale, t } = useI18n()
const router = useRouter()

const snapshot = useSnapshotQuery(() => props.asset.symbol)
const bars = useSparklineQuery(() => props.asset.symbol)
const ticker = useMarketChannel<TickerData>(() => `ticker:${props.asset.symbol}`)

const base = computed(() => props.asset.symbol.split('/')[0])
const quote = computed(() => props.asset.symbol.split('/')[1])

const price = computed(() => ticker.value?.p ?? snapshot.data.value?.price ?? null)
const change = computed(() =>
  ticker.value ? ticker.value.chg24h : (snapshot.data.value?.changePercent24h ?? null),
)
const trend = computed(() => direction(change.value))

/** Fixed per pair (from the first known price), so the digits do not shift. */
const digits = computed(() => {
  const reference = snapshot.data.value?.open24h ?? snapshot.data.value?.price ?? price.value
  return reference === null ? 2 : priceDigits(reference, props.asset.priceIncrement)
})

const formattedPrice = computed(() =>
  price.value === null ? null : formatDecimal(price.value, digits.value, locale.value),
)
const formattedChange = computed(() =>
  change.value === null ? null : formatPercentChange(change.value, locale.value),
)

/** Closes of the last 24 hours, with the live price as the last point. */
const trendValues = computed(() => {
  const closes = (bars.data.value ?? []).map((bar) => Number(bar.close))
  if (price.value !== null && closes.length > 0) closes.push(Number(price.value))
  return closes
})

const tradePath = computed(() => `/trade/${toPathSymbol(props.asset.symbol)}`)

function open() {
  void router.push(tradePath.value)
}
</script>

<template>
  <tr
    class="cursor-pointer border-b border-border transition-colors last:border-0 hover:bg-muted/60"
    :data-symbol="asset.symbol"
    @click="open"
  >
    <td class="py-4 pr-4 pl-6">
      <RouterLink
        :to="tradePath"
        class="font-semibold outline-none focus-visible:underline"
        @click.stop
      >
        {{ base }}<span class="font-normal text-muted-foreground">/{{ quote }}</span>
      </RouterLink>
    </td>
    <td class="px-4 py-4 text-right tabular-nums" data-testid="price">
      <span v-if="formattedPrice">{{ formattedPrice }}</span>
      <Skeleton v-else-if="snapshot.isPending.value" class="ml-auto h-5 w-24" />
      <span v-else class="text-muted-foreground">{{ $t('market.noValue') }}</span>
    </td>
    <td
      :class="
        cn(
          'px-4 py-4 text-right font-medium tabular-nums',
          trend === 'up' && 'text-up',
          trend === 'down' && 'text-down',
          trend === 'flat' && 'text-muted-foreground',
        )
      "
      data-testid="change"
      :data-direction="trend"
    >
      <span v-if="formattedChange">{{ formattedChange }}</span>
      <span v-else class="text-muted-foreground">{{ $t('market.noValue') }}</span>
    </td>
    <td class="hidden py-2 pr-6 pl-4 sm:table-cell">
      <div class="flex justify-end">
        <SparkLine
          :values="trendValues"
          :direction="trend"
          :label="t('market.trendOf', { symbol: asset.symbol })"
        />
      </div>
    </td>
  </tr>
</template>
