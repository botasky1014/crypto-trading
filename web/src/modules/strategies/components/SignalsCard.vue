<script setup lang="ts">
import { computed, ref, watch } from 'vue'
import { useI18n } from 'vue-i18n'

import OrderDetailDrawer from '@/modules/orders/components/OrderDetailDrawer.vue'
import ErrorAlert from '@/shared/components/ErrorAlert.vue'
import { Badge } from '@/shared/components/ui/badge'
import { Button } from '@/shared/components/ui/button'
import { Card, CardContent, CardHeader, CardTitle } from '@/shared/components/ui/card'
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

import { type Signal, SIGNALS_PAGE_SIZE, type Strategy, useSignalsQuery } from '../api/strategies'

/**
 * Signals of one instance, newest first (design.md 12.1): side, order type, size, limit price,
 * and the order placed for it with its status; the order opens in the order details.
 */
const props = defineProps<{ strategy: Strategy }>()
const emit = defineEmits<{ close: [] }>()

const { t, te, locale } = useI18n()
const digits = useAssetDigits()

const page = ref(1)
watch(
  () => props.strategy.id,
  () => (page.value = 1),
)
const signals = useSignalsQuery(() => props.strategy.id, page)
const pages = computed(() =>
  Math.max(1, Math.ceil((signals.data.value?.total ?? 0) / SIGNALS_PAGE_SIZE)),
)
const orderId = ref<number | null>(null)

const base = computed(() => props.strategy.symbol.split('/')[0] ?? props.strategy.symbol)
const quote = computed(() => props.strategy.symbol.split('/')[1] ?? 'USD')

function size(signal: Signal): string {
  if (signal.qty !== null)
    return `${formatDecimal(signal.qty, digits(base.value), locale.value)} ${base.value}`
  if (signal.notional !== null)
    return `${formatDecimal(signal.notional, digits(quote.value), locale.value)} ${quote.value}`
  return '-'
}

function status(signal: Signal): string {
  const code = signal.orderStatus
  if (code === null) return '-'
  for (const key of [`orders.status.${code}`, `strategies.signals.status.${code}`]) {
    if (te(key)) return t(key)
  }
  return code
}
</script>

<template>
  <Card data-testid="signals">
    <CardHeader class="flex flex-row items-center justify-between gap-4">
      <CardTitle>{{
        $t('strategies.signals.title', {
          type: $t(`strategies.types.${strategy.type}`),
          symbol: strategy.symbol,
        })
      }}</CardTitle>
      <Button size="sm" variant="outline" @click="emit('close')">{{
        $t('strategies.signals.close')
      }}</Button>
    </CardHeader>
    <CardContent class="space-y-4">
      <ErrorAlert
        v-if="signals.isError.value"
        :error="signals.error.value"
        :retry="() => signals.refetch()"
      />
      <Skeleton v-else-if="signals.isPending.value" class="h-24" />
      <p
        v-else-if="!signals.data.value?.items.length"
        class="py-6 text-center text-muted-foreground"
        data-testid="signals-empty"
      >
        {{ $t('strategies.signals.empty') }}
      </p>
      <template v-else>
        <Table>
          <TableHeader>
            <TableRow>
              <TableHead>{{ $t('strategies.signals.columns.time') }}</TableHead>
              <TableHead>{{ $t('strategies.signals.columns.side') }}</TableHead>
              <TableHead class="text-right">{{ $t('strategies.signals.columns.size') }}</TableHead>
              <TableHead class="text-right">{{ $t('strategies.signals.columns.price') }}</TableHead>
              <TableHead>{{ $t('strategies.signals.columns.order') }}</TableHead>
              <TableHead>{{ $t('strategies.signals.columns.status') }}</TableHead>
            </TableRow>
          </TableHeader>
          <TableBody>
            <TableRow
              v-for="signal in signals.data.value.items"
              :key="signal.id"
              :data-signal-id="signal.id"
            >
              <TableCell class="whitespace-nowrap text-muted-foreground">{{
                formatDateTime(signal.triggeredAt, locale)
              }}</TableCell>
              <TableCell
                :class="
                  signal.side === 'BUY' ? 'text-up' : signal.side === 'SELL' ? 'text-down' : ''
                "
                >{{ signal.side ? $t(`orders.side.${signal.side}`) : signal.action }}</TableCell
              >
              <TableCell class="text-right tabular-nums">{{ size(signal) }}</TableCell>
              <TableCell class="text-right tabular-nums">{{
                signal.limitPrice === null
                  ? $t('strategies.signals.market')
                  : formatDecimal(signal.limitPrice, digits(quote), locale)
              }}</TableCell>
              <TableCell>
                <Button
                  v-if="signal.orderId !== null"
                  size="sm"
                  variant="link"
                  class="h-auto px-0"
                  data-testid="signal-order"
                  @click="orderId = signal.orderId"
                  >#{{ signal.orderId }}</Button
                >
                <span v-else class="text-muted-foreground">{{
                  $t('strategies.signals.noOrder')
                }}</span>
              </TableCell>
              <TableCell>
                <Badge variant="outline" data-testid="signal-status">{{ status(signal) }}</Badge>
              </TableCell>
            </TableRow>
          </TableBody>
        </Table>
        <div v-if="pages > 1" class="flex items-center justify-end gap-2 text-sm">
          <span class="text-muted-foreground">{{ $t('common.pageOf', { page, pages }) }}</span>
          <Button size="sm" variant="outline" :disabled="page <= 1" @click="page -= 1">{{
            $t('common.previous')
          }}</Button>
          <Button size="sm" variant="outline" :disabled="page >= pages" @click="page += 1">{{
            $t('common.next')
          }}</Button>
        </div>
      </template>
    </CardContent>
    <OrderDetailDrawer v-model="orderId" />
  </Card>
</template>
