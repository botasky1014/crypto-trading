<script setup lang="ts">
import { computed } from 'vue'
import { useI18n } from 'vue-i18n'

import { useAssetsQuery } from '@/modules/market/api/market'
import { toPathSymbol } from '@/modules/market/types'
import { cn } from '@/shared/utils/cn'
import { direction, formatDecimal, formatPercentChange } from '@/shared/utils/decimal'

/** Pair switch, last price and 24-hour change of the trade page. */
const props = defineProps<{
  symbol: string
  price: string | null
  change: string | null
  priceDigits: number
}>()

const { locale } = useI18n()
const assets = useAssetsQuery()
const trend = computed(() => direction(props.change))
</script>

<template>
  <div class="flex flex-wrap items-end justify-between gap-4">
    <div class="space-y-3">
      <nav class="flex flex-wrap gap-2" :aria-label="$t('trade.pairs')">
        <RouterLink
          v-for="asset in assets.data.value ?? []"
          :key="asset.symbol"
          :to="`/trade/${toPathSymbol(asset.symbol)}`"
          :class="
            cn(
              'rounded-full px-3 py-1 text-xs font-medium text-muted-foreground hover:bg-muted',
              asset.symbol === symbol && 'bg-accent text-accent-foreground',
            )
          "
          :aria-current="asset.symbol === symbol ? 'page' : undefined"
        >
          {{ asset.symbol }}
        </RouterLink>
      </nav>
      <h1 class="text-2xl font-semibold tracking-tight">{{ symbol }}</h1>
    </div>
    <div class="text-right tabular-nums">
      <p class="text-2xl font-semibold" data-testid="last-price">
        {{ price ? formatDecimal(price, priceDigits, locale) : $t('market.noValue') }}
      </p>
      <p
        :class="
          cn(
            'text-sm font-medium',
            trend === 'up' && 'text-up',
            trend === 'down' && 'text-down',
            trend === 'flat' && 'text-muted-foreground',
          )
        "
        data-testid="last-change"
      >
        {{ change ? formatPercentChange(change, locale) : $t('market.noValue') }}
      </p>
    </div>
  </div>
</template>
