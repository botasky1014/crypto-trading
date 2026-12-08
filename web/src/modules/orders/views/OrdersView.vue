<script setup lang="ts">
import { computed, ref, watch } from 'vue'

import { useAssetsQuery } from '@/modules/market/api/market'
import ErrorAlert from '@/shared/components/ErrorAlert.vue'
import { Button } from '@/shared/components/ui/button'
import { Card, CardContent, CardHeader, CardTitle } from '@/shared/components/ui/card'
import { Label } from '@/shared/components/ui/label'
import { Skeleton } from '@/shared/components/ui/skeleton'

import { useOrderUpdates } from '../api/orderUpdates'
import {
  HISTORY_PAGE_SIZE,
  OPEN_STATUSES,
  type OrderFilter,
  type OrderStatus,
  useOrdersQuery,
} from '../api/orders'
import OrderDetailDrawer from '../components/OrderDetailDrawer.vue'
import OrderTable from '../components/OrderTable.vue'

/**
 * Order history (design.md 12.1, P5-T09): all of the user's orders, newest first, filtered by
 * status group and pair, paged; a row opens the details with the fills. Live via user:orders.
 */
const STATUS_GROUPS = {
  all: [],
  open: OPEN_STATUSES,
  filled: ['FILLED'],
  canceled: ['CANCELED', 'EXPIRED'],
  rejected: ['REJECTED', 'REJECTED_LOCAL'],
} satisfies Record<string, readonly OrderStatus[]>
type StatusGroup = keyof typeof STATUS_GROUPS
const groups = Object.keys(STATUS_GROUPS) as StatusGroup[]

useOrderUpdates()
const assets = useAssetsQuery()

const group = ref<StatusGroup>('all')
const symbol = ref<string>('')
const page = ref(1)
watch([group, symbol], () => (page.value = 1))

const filter = computed<OrderFilter>(() => ({
  statuses: STATUS_GROUPS[group.value],
  symbol: symbol.value || null,
}))
const orders = useOrdersQuery(filter, page)
const pages = computed(() =>
  Math.max(1, Math.ceil((orders.data.value?.total ?? 0) / HISTORY_PAGE_SIZE)),
)
const detailId = ref<number | null>(null)
</script>

<template>
  <div class="space-y-6">
    <h1 class="text-2xl font-semibold">{{ $t('pages.orders') }}</h1>
    <Card>
      <CardHeader class="flex flex-row flex-wrap items-center justify-between gap-4">
        <CardTitle>{{ $t('orders.history.title') }}</CardTitle>
        <div class="flex flex-wrap items-center gap-4">
          <div class="flex flex-wrap gap-2" role="group" :aria-label="$t('orders.history.status')">
            <Button
              v-for="item in groups"
              :key="item"
              size="sm"
              :variant="group === item ? 'default' : 'outline'"
              :aria-pressed="group === item"
              :data-group="item"
              @click="group = item"
              >{{ $t(`orders.history.groups.${item}`) }}</Button
            >
          </div>
          <div class="flex items-center gap-2">
            <Label for="orders-symbol">{{ $t('orders.columns.symbol') }}</Label>
            <select
              id="orders-symbol"
              v-model="symbol"
              class="h-8 rounded-full border bg-background px-3 text-sm"
              data-testid="symbol-filter"
            >
              <option value="">{{ $t('orders.history.allSymbols') }}</option>
              <option
                v-for="asset in assets.data.value ?? []"
                :key="asset.symbol"
                :value="asset.symbol"
              >
                {{ asset.symbol }}
              </option>
            </select>
          </div>
        </div>
      </CardHeader>
      <CardContent class="space-y-4">
        <ErrorAlert
          v-if="orders.isError.value"
          :error="orders.error.value"
          :retry="() => orders.refetch()"
        />
        <Skeleton v-else-if="orders.isPending.value" class="h-24" />
        <p
          v-else-if="!orders.data.value?.items.length"
          class="py-6 text-center text-muted-foreground"
          data-testid="orders-empty"
        >
          {{ $t('orders.history.empty') }}
        </p>
        <template v-else>
          <OrderTable
            :orders="orders.data.value.items"
            data-testid="order-history"
            @details="(order) => (detailId = order.orderId)"
          />
          <div class="flex items-center justify-end gap-2 text-sm">
            <span class="text-muted-foreground" data-testid="page-info">{{
              $t('orders.history.page', {
                page,
                pages,
                total: orders.data.value.total,
              })
            }}</span>
            <Button
              size="sm"
              variant="outline"
              :disabled="page <= 1"
              data-testid="prev-page"
              @click="page--"
              >{{ $t('common.previous') }}</Button
            >
            <Button
              size="sm"
              variant="outline"
              :disabled="page >= pages"
              data-testid="next-page"
              @click="page++"
              >{{ $t('common.next') }}</Button
            >
          </div>
        </template>
      </CardContent>
    </Card>
    <OrderDetailDrawer v-model="detailId" />
  </div>
</template>
