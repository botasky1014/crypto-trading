<script setup lang="ts">
import { computed } from 'vue'
import { useI18n } from 'vue-i18n'

import ErrorAlert from '@/shared/components/ErrorAlert.vue'
import { Badge } from '@/shared/components/ui/badge'
import {
  Dialog,
  DialogContent,
  DialogDescription,
  DialogHeader,
  DialogTitle,
} from '@/shared/components/ui/dialog'
import { Skeleton } from '@/shared/components/ui/skeleton'
import {
  Table,
  TableBody,
  TableCell,
  TableHead,
  TableHeader,
  TableRow,
} from '@/shared/components/ui/table'
import { useAssetDigits } from '@/shared/composables/useAssetDigits'
import { formatDecimal } from '@/shared/utils/decimal'
import { formatDateTime } from '@/shared/utils/format'

import { useOrderDetailQuery } from '../api/orders'
import { useRejectReason } from '../utils/rejectReason'
import OrderStatusBadge from './OrderStatusBadge.vue'

/** A drawer from the right with one order and its fills (`GET /api/orders/{id}`). */
const orderId = defineModel<number | null>({ required: true })

const { locale } = useI18n()
const digits = useAssetDigits()
const rejectReason = useRejectReason()
const detail = useOrderDetailQuery(orderId)

const order = computed(() => detail.data.value?.order)
const base = computed(() => order.value?.symbol.split('/')[0] ?? '')

function amount(value: string | null | undefined, asset: string): string {
  return value === null || value === undefined
    ? '-'
    : formatDecimal(value, digits(asset), locale.value)
}

const open = computed({
  get: () => orderId.value !== null,
  set: (value: boolean) => {
    if (!value) orderId.value = null
  },
})
</script>

<template>
  <Dialog v-model:open="open">
    <DialogContent
      class="top-0 right-0 left-auto h-dvh max-w-md translate-x-0 translate-y-0 content-start overflow-y-auto rounded-none sm:max-w-md"
      data-testid="order-detail"
    >
      <DialogHeader>
        <DialogTitle>{{ $t('orders.detail.title', { id: orderId ?? '' }) }}</DialogTitle>
        <DialogDescription>{{ $t('orders.detail.description') }}</DialogDescription>
      </DialogHeader>

      <ErrorAlert
        v-if="detail.isError.value"
        :error="detail.error.value"
        :retry="() => detail.refetch()"
      />
      <Skeleton v-else-if="!order" class="h-40" />
      <template v-else>
        <dl class="grid grid-cols-2 gap-x-4 gap-y-2 text-sm">
          <dt class="text-muted-foreground">{{ $t('orders.columns.status') }}</dt>
          <dd><OrderStatusBadge :status="order.status" /></dd>
          <template v-if="order.rejectReason">
            <dt class="text-muted-foreground">{{ $t('orders.detail.rejectReason') }}</dt>
            <dd data-testid="detail-reject-reason">{{ rejectReason(order.rejectReason) }}</dd>
          </template>
          <dt class="text-muted-foreground">{{ $t('orders.columns.symbol') }}</dt>
          <dd>{{ order.symbol }}</dd>
          <dt class="text-muted-foreground">{{ $t('orders.columns.side') }}</dt>
          <dd :class="order.side === 'BUY' ? 'text-up' : 'text-down'">
            {{ $t(`orders.side.${order.side}`) }}
          </dd>
          <dt class="text-muted-foreground">{{ $t('orders.columns.type') }}</dt>
          <dd>{{ $t(`orders.type.${order.type}`) }} · {{ order.tif }}</dd>
          <dt class="text-muted-foreground">{{ $t('orders.columns.price') }}</dt>
          <dd>
            {{
              order.limitPrice === null ? $t('orders.marketPrice') : amount(order.limitPrice, 'USD')
            }}
          </dd>
          <dt class="text-muted-foreground">{{ $t('orders.columns.size') }}</dt>
          <dd>
            <template v-if="order.qty !== null">{{ amount(order.qty, base) }} {{ base }}</template>
            <template v-else>{{ `${amount(order.notional, 'USD')} USD` }}</template>
          </dd>
          <dt class="text-muted-foreground">{{ $t('orders.columns.filled') }}</dt>
          <dd>{{ amount(order.filledQty, base) }} {{ base }}</dd>
          <dt class="text-muted-foreground">{{ $t('orders.columns.avgPrice') }}</dt>
          <dd>{{ amount(order.avgFillPrice, 'USD') }}</dd>
          <dt class="text-muted-foreground">{{ $t('orders.columns.time') }}</dt>
          <dd>{{ formatDateTime(order.createdAt, locale) }}</dd>
          <dt class="text-muted-foreground">{{ $t('orders.detail.clientOrderId') }}</dt>
          <dd class="break-all">{{ order.clientOrderId }}</dd>
        </dl>

        <h3 class="pt-2 text-sm font-medium">{{ $t('orders.detail.fills') }}</h3>
        <p
          v-if="!detail.data.value?.fills.length"
          class="text-sm text-muted-foreground"
          data-testid="fills-empty"
        >
          {{ $t('orders.detail.noFills') }}
        </p>
        <Table v-else>
          <TableHeader>
            <TableRow>
              <TableHead>{{ $t('orders.columns.time') }}</TableHead>
              <TableHead class="text-right">{{ $t('orders.columns.price') }}</TableHead>
              <TableHead class="text-right">{{ $t('orders.columns.size') }}</TableHead>
            </TableRow>
          </TableHeader>
          <TableBody>
            <TableRow
              v-for="(fill, index) in detail.data.value?.fills"
              :key="index"
              data-testid="fill"
            >
              <TableCell class="whitespace-nowrap text-muted-foreground">
                {{ formatDateTime(fill.filledAt, locale) }}
                <Badge v-if="fill.recovered" variant="outline" class="ml-1">{{
                  $t('orders.detail.recovered')
                }}</Badge>
              </TableCell>
              <TableCell class="text-right">{{ amount(fill.price, 'USD') }}</TableCell>
              <TableCell class="text-right">{{ amount(fill.qty, base) }}</TableCell>
            </TableRow>
          </TableBody>
        </Table>
      </template>
    </DialogContent>
  </Dialog>
</template>
