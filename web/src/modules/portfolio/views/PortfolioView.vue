<script setup lang="ts">
import { computed, ref } from 'vue'
import { useI18n } from 'vue-i18n'

import ErrorAlert from '@/shared/components/ErrorAlert.vue'
import { USD_DIGITS } from '@/shared/composables/useAssetDigits'
import {
  Card,
  CardAction,
  CardContent,
  CardDescription,
  CardHeader,
  CardTitle,
} from '@/shared/components/ui/card'
import { Skeleton } from '@/shared/components/ui/skeleton'
import { direction, formatDecimal } from '@/shared/utils/decimal'

import {
  type EquityRange,
  useBalances,
  useEquityCurve,
  useLivePrices,
  usePortfolio,
} from '../api/portfolio'
import AllocationChart from '../components/AllocationChart.vue'
import BalanceTable from '../components/BalanceTable.vue'
import EquityChart from '../components/EquityChart.vue'
import HoldingsTable from '../components/HoldingsTable.vue'
import RangeTabs from '../components/RangeTabs.vue'
import { revalue } from '../utils/valuation'

/**
 * Portfolio (design.md 12.1, P7-T03): totals, the equity curve, the allocation and the holdings
 * from ledger's read model, revalued at the live ticker prices; refetched after balance pushes.
 * The balances (available / frozen) stay below.
 */
const { locale } = useI18n()
const CURRENCY = 'USD'
const balances = useBalances()
const portfolio = usePortfolio()
const range = ref<EquityRange>('7d')
const curve = useEquityCurve(range)

const heldAssets = computed(() =>
  (portfolio.data.value?.positions ?? []).map((p) => p.asset).filter((asset) => asset !== 'USD'),
)
const prices = useLivePrices(heldAssets)
const live = computed(() =>
  portfolio.data.value ? revalue(portfolio.data.value, prices.value) : undefined,
)

function usd(value: string): string {
  return formatDecimal(value, USD_DIGITS, locale.value)
}

function signedUsd(value: string): string {
  return direction(value) === 'up' ? `+${usd(value)}` : usd(value)
}

function tone(value: string): string {
  const dir = direction(value)
  return dir === 'up' ? 'text-up' : dir === 'down' ? 'text-down' : ''
}

const totals = computed(() => {
  const value = live.value
  if (!value) return []
  return [
    { key: 'equity', amount: usd(value.equity), tone: '' },
    {
      key: 'unrealizedPnl',
      amount: signedUsd(value.unrealizedPnl),
      tone: tone(value.unrealizedPnl),
    },
    {
      key: 'realizedPnlToday',
      amount: signedUsd(value.realizedPnlToday),
      tone: tone(value.realizedPnlToday),
    },
    {
      key: 'realizedPnlTotal',
      amount: signedUsd(value.realizedPnlTotal),
      tone: tone(value.realizedPnlTotal),
    },
  ]
})
</script>

<template>
  <section class="space-y-6">
    <h1 class="text-3xl font-semibold tracking-tight">{{ $t('pages.portfolio') }}</h1>

    <ErrorAlert
      v-if="portfolio.isError.value"
      :error="portfolio.error.value"
      :retry="() => portfolio.refetch()"
    />
    <div
      v-else-if="!live"
      :aria-label="$t('common.loading')"
      class="grid gap-4 sm:grid-cols-2 lg:grid-cols-4"
    >
      <Skeleton v-for="n in 4" :key="n" class="h-24" />
    </div>
    <template v-else>
      <div class="grid gap-4 sm:grid-cols-2 lg:grid-cols-4">
        <Card v-for="total in totals" :key="total.key" class="gap-2 py-5">
          <CardHeader class="px-5">
            <CardDescription>{{ $t(`portfolio.totals.${total.key}`) }}</CardDescription>
          </CardHeader>
          <CardContent class="px-5">
            <p
              class="text-2xl font-semibold tabular-nums"
              :class="total.tone"
              :data-testid="`total-${total.key}`"
            >
              {{ total.amount }}
              <span class="text-sm font-normal text-muted-foreground">{{ CURRENCY }}</span>
            </p>
          </CardContent>
        </Card>
      </div>

      <div class="grid gap-6 lg:grid-cols-3">
        <Card class="lg:col-span-2">
          <CardHeader>
            <CardTitle>{{ $t('portfolio.equity.title') }}</CardTitle>
            <CardDescription>{{ $t('portfolio.equity.description') }}</CardDescription>
            <CardAction><RangeTabs v-model="range" /></CardAction>
          </CardHeader>
          <CardContent>
            <ErrorAlert
              v-if="curve.isError.value"
              :error="curve.error.value"
              :retry="() => curve.refetch()"
            />
            <Skeleton v-else-if="!curve.data.value" class="h-64" />
            <template v-else>
              <EquityChart :curve="curve.data.value" :live-equity="live.equity" />
              <p
                v-if="!curve.data.value.points.length"
                class="mt-2 text-sm text-muted-foreground"
                data-testid="equity-no-history"
              >
                {{ $t('portfolio.equity.noHistory') }}
              </p>
            </template>
          </CardContent>
        </Card>

        <Card>
          <CardHeader>
            <CardTitle>{{ $t('portfolio.allocation.title') }}</CardTitle>
          </CardHeader>
          <CardContent>
            <p
              v-if="!live.positions.length"
              class="py-8 text-center text-muted-foreground"
              data-testid="allocation-empty"
            >
              {{ $t('portfolio.holdings.empty') }}
            </p>
            <AllocationChart v-else :portfolio="live" />
          </CardContent>
        </Card>
      </div>

      <Card>
        <CardHeader>
          <CardTitle>{{ $t('portfolio.holdings.title') }}</CardTitle>
          <CardDescription>{{ $t('portfolio.holdings.description') }}</CardDescription>
        </CardHeader>
        <CardContent>
          <p
            v-if="!live.positions.length"
            class="py-8 text-center text-muted-foreground"
            data-testid="holdings-empty"
          >
            {{ $t('portfolio.holdings.empty') }}
          </p>
          <HoldingsTable v-else :positions="live.positions" />
        </CardContent>
      </Card>
    </template>

    <Card>
      <CardHeader>
        <CardTitle>{{ $t('portfolio.balances.title') }}</CardTitle>
        <CardDescription>{{ $t('portfolio.balances.description') }}</CardDescription>
      </CardHeader>
      <CardContent>
        <ErrorAlert
          v-if="balances.isError.value"
          :error="balances.error.value"
          :retry="() => balances.refetch()"
        />
        <div
          v-else-if="balances.isPending.value"
          :aria-label="$t('common.loading')"
          class="space-y-2"
        >
          <Skeleton class="h-10" />
          <Skeleton class="h-10" />
        </div>
        <p
          v-else-if="!balances.data.value?.length"
          class="py-8 text-center text-muted-foreground"
          data-testid="balances-empty"
        >
          {{ $t('portfolio.balances.empty') }}
        </p>
        <BalanceTable v-else :balances="balances.data.value" />
      </CardContent>
    </Card>
  </section>
</template>
