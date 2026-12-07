<script setup lang="ts">
import { shallowRef, watch } from 'vue'
import { useI18n } from 'vue-i18n'

import { type TradeData, useMarketChannel } from '@/shared/composables/useMarketStream'
import { cn } from '@/shared/utils/cn'
import { formatDecimal } from '@/shared/utils/decimal'

/**
 * Latest trades, newest first (design.md 7.3 `trades:<symbol>`: every trade, the last 50 when
 * subscribing). Price colored by the taker's side.
 */
const props = defineProps<{ symbol: string; priceDigits: number; sizeDigits: number }>()

/** Rows kept on screen. */
const MAX_ROWS = 50

const { locale } = useI18n()
const batch = useMarketChannel<TradeData[]>(() => `trades:${props.symbol}`)
const trades = shallowRef<TradeData[]>([])

watch(batch, (items) => {
  if (!items?.length) return
  trades.value = [...items].reverse().concat(trades.value).slice(0, MAX_ROWS)
})

function time(ts: number) {
  return new Intl.DateTimeFormat(locale.value, {
    hour: '2-digit',
    minute: '2-digit',
    second: '2-digit',
    hour12: false,
  }).format(ts)
}
</script>

<template>
  <table class="w-full text-xs tabular-nums" data-testid="recent-trades">
    <thead>
      <tr class="text-muted-foreground">
        <th scope="col" class="py-1.5 pl-4 text-left font-medium">
          {{ $t('trade.trades.price') }}
        </th>
        <th scope="col" class="py-1.5 text-right font-medium">{{ $t('trade.trades.size') }}</th>
        <th scope="col" class="py-1.5 pr-4 text-right font-medium">
          {{ $t('trade.trades.time') }}
        </th>
      </tr>
    </thead>
    <tbody>
      <tr v-if="trades.length === 0">
        <td colspan="3" class="px-4 py-6 text-center text-muted-foreground">
          {{ $t('trade.trades.empty') }}
        </td>
      </tr>
      <tr
        v-for="(trade, index) in trades"
        :key="`${trade.ts}-${index}-${trade.p}`"
        data-testid="trade"
      >
        <td
          :class="
            cn(
              'py-0.5 pl-4',
              trade.side === 'BUY' && 'text-up',
              trade.side === 'SELL' && 'text-down',
            )
          "
          :data-side="trade.side ?? 'NONE'"
        >
          {{ formatDecimal(trade.p, priceDigits, locale) }}
        </td>
        <td class="py-0.5 text-right">{{ formatDecimal(trade.s, sizeDigits, locale) }}</td>
        <td class="py-0.5 pr-4 text-right text-muted-foreground">{{ time(trade.ts) }}</td>
      </tr>
    </tbody>
  </table>
</template>
