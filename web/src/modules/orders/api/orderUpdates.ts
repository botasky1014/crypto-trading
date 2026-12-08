import { useQueryClient } from '@tanstack/vue-query'
import { watch } from 'vue'
import { useI18n } from 'vue-i18n'

import { useAssetDigits } from '@/shared/composables/useAssetDigits'
import { type OrderData, useMarketChannel } from '@/shared/composables/useMarketStream'
import { useToastStore } from '@/shared/stores/toasts'
import { formatDecimal } from '@/shared/utils/decimal'

import { useRejectReason } from '../utils/rejectReason'
import { ORDERS_QUERY_KEY } from './orders'

/**
 * Follows `user:orders` (design.md 7.3, P5-T09): every change refreshes the order queries, and
 * fills, rejections, cancels and expiries are announced with a toast. Pages showing orders call
 * this once (the trade page and the order history).
 */
export function useOrderUpdates() {
  const queryClient = useQueryClient()
  const toasts = useToastStore()
  const { t, locale } = useI18n()
  const digits = useAssetDigits()
  const rejectReason = useRejectReason()
  const changes = useMarketChannel<OrderData[]>('user:orders')

  function announce(change: OrderData) {
    const [base = change.symbol, quote = 'USD'] = change.symbol.split('/')
    const params = {
      id: String(change.orderId),
      side: t(`orders.side.${change.side}`),
      symbol: change.symbol,
    }
    switch (change.eventType) {
      case 'OrderFilled':
        toasts.show({
          variant: 'success',
          title: t(
            change.status === 'FILLED' ? 'orders.toast.filled' : 'orders.toast.partiallyFilled',
            params,
          ),
          description: t('orders.toast.fill', {
            qty: formatDecimal(change.fillQty ?? '0', digits(base), locale.value),
            asset: base,
            price: formatDecimal(change.fillPrice ?? '0', digits(quote), locale.value),
          }),
        })
        break
      case 'OrderRejected':
        toasts.show({
          variant: 'error',
          title: t('orders.toast.rejected', params),
          description: rejectReason(change.rejectReason),
        })
        break
      case 'OrderCanceled':
        toasts.show({ variant: 'info', title: t('orders.toast.canceled', params) })
        break
      case 'OrderExpired':
        toasts.show({ variant: 'info', title: t('orders.toast.expired', params) })
        break
      default:
        break
    }
  }

  watch(changes, (items) => {
    if (!items?.length) return
    void queryClient.invalidateQueries({ queryKey: ORDERS_QUERY_KEY })
    items.forEach(announce)
  })
}
