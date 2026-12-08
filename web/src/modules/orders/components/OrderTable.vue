<script setup lang="ts">
import { useI18n } from 'vue-i18n'

import { Button } from '@/shared/components/ui/button'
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

import { isCancelable, type Order } from '../api/orders'
import { useRejectReason } from '../utils/rejectReason'
import OrderStatusBadge from './OrderStatusBadge.vue'

/**
 * Orders as a table: time, pair, side (rising / falling color), type, price, quantity or amount,
 * filled, status. Open orders get a cancel button, every row a details button.
 */
const props = defineProps<{
  orders: Order[]
  /** Shows the cancel column (open orders). */
  cancelable?: boolean
  /** Order being canceled right now (its button is disabled). */
  canceling?: number | null
}>()
const emit = defineEmits<{ cancel: [order: Order]; details: [order: Order] }>()

const { locale } = useI18n()
const digits = useAssetDigits()
const rejectReason = useRejectReason()

function base(order: Order): string {
  return order.symbol.split('/')[0] ?? order.symbol
}

function amount(value: string | null, asset: string): string {
  return value === null ? '-' : formatDecimal(value, digits(asset), locale.value)
}

function canCancel(order: Order): boolean {
  return props.cancelable === true && isCancelable(order.status)
}
</script>

<template>
  <Table>
    <TableHeader>
      <TableRow>
        <TableHead>{{ $t('orders.columns.time') }}</TableHead>
        <TableHead>{{ $t('orders.columns.symbol') }}</TableHead>
        <TableHead>{{ $t('orders.columns.side') }}</TableHead>
        <TableHead>{{ $t('orders.columns.type') }}</TableHead>
        <TableHead class="text-right">{{ $t('orders.columns.price') }}</TableHead>
        <TableHead class="text-right">{{ $t('orders.columns.size') }}</TableHead>
        <TableHead class="text-right">{{ $t('orders.columns.filled') }}</TableHead>
        <TableHead class="text-right">{{ $t('orders.columns.avgPrice') }}</TableHead>
        <TableHead>{{ $t('orders.columns.status') }}</TableHead>
        <TableHead class="text-right">
          <span class="sr-only">{{ $t('orders.columns.actions') }}</span>
        </TableHead>
      </TableRow>
    </TableHeader>
    <TableBody>
      <TableRow v-for="order in orders" :key="order.orderId" :data-order-id="order.orderId">
        <TableCell class="whitespace-nowrap text-muted-foreground">{{
          formatDateTime(order.createdAt, locale)
        }}</TableCell>
        <TableCell>{{ order.symbol }}</TableCell>
        <TableCell :class="order.side === 'BUY' ? 'text-up' : 'text-down'" data-testid="side">{{
          $t(`orders.side.${order.side}`)
        }}</TableCell>
        <TableCell>{{ $t(`orders.type.${order.type}`) }} · {{ order.tif }}</TableCell>
        <TableCell class="text-right">
          {{
            order.limitPrice === null ? $t('orders.marketPrice') : amount(order.limitPrice, 'USD')
          }}
        </TableCell>
        <TableCell class="text-right" data-testid="size">
          <template v-if="order.qty !== null">{{ amount(order.qty, base(order)) }}</template>
          <template v-else>{{ `${amount(order.notional, 'USD')} USD` }}</template>
        </TableCell>
        <TableCell class="text-right" data-testid="filled">{{
          amount(order.filledQty, base(order))
        }}</TableCell>
        <TableCell class="text-right">{{ amount(order.avgFillPrice, 'USD') }}</TableCell>
        <TableCell>
          <div class="flex flex-col items-start gap-1">
            <OrderStatusBadge :status="order.status" />
            <span
              v-if="order.rejectReason"
              class="text-xs text-muted-foreground"
              data-testid="reject-reason"
              >{{ rejectReason(order.rejectReason) }}</span
            >
          </div>
        </TableCell>
        <TableCell class="text-right whitespace-nowrap">
          <Button
            v-if="canCancel(order)"
            size="xs"
            variant="outline"
            data-testid="cancel"
            :disabled="canceling === order.orderId"
            @click="emit('cancel', order)"
            >{{ $t('orders.cancel') }}</Button
          >
          <Button size="xs" variant="ghost" data-testid="details" @click="emit('details', order)">{{
            $t('orders.details')
          }}</Button>
        </TableCell>
      </TableRow>
    </TableBody>
  </Table>
</template>
