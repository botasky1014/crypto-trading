<script setup lang="ts">
import { computed, ref } from 'vue'
import { useI18n } from 'vue-i18n'

import ErrorAlert from '@/shared/components/ErrorAlert.vue'
import { Skeleton } from '@/shared/components/ui/skeleton'
import { useErrorMessage } from '@/shared/composables/useErrorMessage'
import { useToastStore } from '@/shared/stores/toasts'

import {
  OPEN_ORDERS_SIZE,
  OPEN_STATUSES,
  type Order,
  useCancelOrder,
  useOrdersQuery,
} from '../api/orders'
import OrderDetailDrawer from './OrderDetailDrawer.vue'
import OrderTable from './OrderTable.vue'

/** The user's open orders (all pairs), newest first, with cancel; kept current by user:orders. */
const { t } = useI18n()
const errorMessage = useErrorMessage()
const toasts = useToastStore()

const orders = useOrdersQuery({ statuses: OPEN_STATUSES, symbol: null }, 1, OPEN_ORDERS_SIZE)
const cancel = useCancelOrder()
const canceling = ref<number | null>(null)
const detailId = ref<number | null>(null)
const items = computed(() => orders.data.value?.items ?? [])

async function onCancel(order: Order) {
  canceling.value = order.orderId
  try {
    await cancel.mutateAsync(order.orderId)
    toasts.show({
      variant: 'info',
      title: t('orders.toast.cancelRequested', { id: order.orderId }),
    })
  } catch (error) {
    toasts.show({
      variant: 'error',
      title: t('orders.toast.cancelFailed'),
      description: errorMessage(error),
    })
  } finally {
    canceling.value = null
  }
}
</script>

<template>
  <div>
    <ErrorAlert
      v-if="orders.isError.value"
      :error="orders.error.value"
      :retry="() => orders.refetch()"
    />
    <Skeleton v-else-if="orders.isPending.value" class="h-16" />
    <p
      v-else-if="items.length === 0"
      class="py-6 text-center text-sm text-muted-foreground"
      data-testid="open-orders-empty"
    >
      {{ $t('orders.open.empty') }}
    </p>
    <OrderTable
      v-else
      :orders="items"
      cancelable
      :canceling="canceling"
      data-testid="open-orders"
      @cancel="onCancel"
      @details="(order) => (detailId = order.orderId)"
    />
    <OrderDetailDrawer v-model="detailId" />
  </div>
</template>
