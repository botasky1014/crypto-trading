<script setup lang="ts">
import ErrorAlert from '@/shared/components/ErrorAlert.vue'
import {
  Card,
  CardContent,
  CardDescription,
  CardHeader,
  CardTitle,
} from '@/shared/components/ui/card'
import { Skeleton } from '@/shared/components/ui/skeleton'

import { useBalances } from '../api/portfolio'
import BalanceTable from '../components/BalanceTable.vue'

/**
 * Portfolio v0 (P4-T09): the balances, updated live by `user:balances`. The net value curve,
 * the allocation chart and the positions follow in P7 (design.md 12.1).
 */
const balances = useBalances()
</script>

<template>
  <section class="space-y-6">
    <h1 class="text-3xl font-semibold tracking-tight">{{ $t('pages.portfolio') }}</h1>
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
