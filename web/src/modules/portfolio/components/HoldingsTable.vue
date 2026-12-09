<script setup lang="ts">
import { useI18n } from 'vue-i18n'

import { useAssetsQuery } from '@/modules/market/api/market'
import { USD_DIGITS, useAssetDigits } from '@/shared/composables/useAssetDigits'
import {
  Table,
  TableBody,
  TableCell,
  TableHead,
  TableHeader,
  TableRow,
} from '@/shared/components/ui/table'
import { direction, formatDecimal, formatPercentChange, priceDigits } from '@/shared/utils/decimal'

import type { Position } from '../api/portfolio'

/**
 * Holdings (design.md 5.4.7): quantity, average cost, last price, value and unrealized profit,
 * colored by the user's rising / falling colors. USD has no cost or profit of its own.
 */
defineProps<{ positions: Position[] }>()

const { locale } = useI18n()
const digits = useAssetDigits()
const assets = useAssetsQuery()

/** A USD price of the asset, with the digits of its pair's price. */
function price(asset: string, value: string): string {
  const pair = assets.data.value?.find((item) => item.symbol === `${asset}/USD`)
  const places = pair ? priceDigits(value, pair.priceIncrement) : USD_DIGITS
  return formatDecimal(value, places, locale.value)
}

function usd(value: string): string {
  return formatDecimal(value, USD_DIGITS, locale.value)
}

function signedUsd(value: string): string {
  const text = usd(value)
  return direction(value) === 'up' ? `+${text}` : text
}

function tone(value: string | null): string {
  const dir = direction(value)
  return dir === 'up' ? 'text-up' : dir === 'down' ? 'text-down' : 'text-muted-foreground'
}
</script>

<template>
  <Table>
    <TableHeader>
      <TableRow>
        <TableHead>{{ $t('portfolio.holdings.asset') }}</TableHead>
        <TableHead class="text-right">{{ $t('portfolio.holdings.qty') }}</TableHead>
        <TableHead class="text-right">{{ $t('portfolio.holdings.avgCost') }}</TableHead>
        <TableHead class="text-right">{{ $t('portfolio.holdings.price') }}</TableHead>
        <TableHead class="text-right">{{ $t('portfolio.holdings.value') }}</TableHead>
        <TableHead class="text-right">{{ $t('portfolio.holdings.unrealizedPnl') }}</TableHead>
      </TableRow>
    </TableHeader>
    <TableBody>
      <TableRow v-for="position in positions" :key="position.asset" :data-holding="position.asset">
        <TableCell class="font-medium">{{ position.asset }}</TableCell>
        <TableCell class="text-right tabular-nums" data-testid="qty">{{
          formatDecimal(position.qty, digits(position.asset), locale)
        }}</TableCell>
        <template v-if="position.asset === 'USD'">
          <TableCell class="text-right text-muted-foreground" data-testid="avg-cost">-</TableCell>
          <TableCell class="text-right text-muted-foreground" data-testid="price">-</TableCell>
        </template>
        <template v-else>
          <TableCell class="text-right tabular-nums" data-testid="avg-cost">{{
            price(position.asset, position.avgCost)
          }}</TableCell>
          <TableCell class="text-right tabular-nums" data-testid="price">{{
            position.price === null ? '-' : price(position.asset, position.price)
          }}</TableCell>
        </template>
        <TableCell class="text-right tabular-nums" data-testid="value">{{
          usd(position.value)
        }}</TableCell>
        <TableCell class="text-right tabular-nums" data-testid="pnl">
          <span
            v-if="position.asset !== 'USD' && position.unrealizedPnl !== null"
            :class="tone(position.unrealizedPnl)"
          >
            {{ signedUsd(position.unrealizedPnl) }}
            <span v-if="position.unrealizedPnlPercent !== null" class="ml-1 text-xs">{{
              formatPercentChange(position.unrealizedPnlPercent, locale)
            }}</span>
          </span>
          <span v-else class="text-muted-foreground">-</span>
        </TableCell>
      </TableRow>
    </TableBody>
  </Table>
</template>
