<script setup lang="ts">
import ErrorAlert from '@/shared/components/ErrorAlert.vue'
import { Card } from '@/shared/components/ui/card'
import { Skeleton } from '@/shared/components/ui/skeleton'
import { useMarketStream } from '@/shared/composables/useMarketStream'

import { useAssetsQuery } from '../api/market'
import MarketRow from './MarketRow.vue'
import StreamStatusBadge from './StreamStatusBadge.vue'

/** The default pairs with live prices (signed-in users only: the data needs a token). */
const assets = useAssetsQuery()
const stream = useMarketStream()
</script>

<template>
  <section class="space-y-4" aria-labelledby="market-title">
    <div class="flex flex-wrap items-center justify-between gap-3">
      <h1 id="market-title" class="text-2xl font-semibold tracking-tight">
        {{ $t('market.title') }}
      </h1>
      <StreamStatusBadge :status="stream.status.value" />
    </div>

    <ErrorAlert v-if="assets.error.value" :error="assets.error.value" :retry="assets.refetch" />

    <Card v-else class="overflow-hidden p-0">
      <table class="w-full text-sm">
        <thead>
          <tr class="border-b border-border text-xs text-muted-foreground">
            <th scope="col" class="py-3 pr-4 pl-6 text-left font-medium">
              {{ $t('market.columns.pair') }}
            </th>
            <th scope="col" class="px-4 py-3 text-right font-medium">
              {{ $t('market.columns.price') }}
            </th>
            <th scope="col" class="px-4 py-3 text-right font-medium">
              {{ $t('market.columns.change24h') }}
            </th>
            <th scope="col" class="hidden py-3 pr-6 pl-4 text-right font-medium sm:table-cell">
              {{ $t('market.columns.trend24h') }}
            </th>
          </tr>
        </thead>
        <tbody>
          <template v-if="assets.data.value">
            <MarketRow v-for="asset in assets.data.value" :key="asset.symbol" :asset="asset" />
          </template>
          <template v-else>
            <tr v-for="row in 5" :key="row" class="border-b border-border last:border-0">
              <td colspan="4" class="px-6 py-4">
                <Skeleton class="h-6 w-full" />
              </td>
            </tr>
          </template>
        </tbody>
      </table>
    </Card>
  </section>
</template>
