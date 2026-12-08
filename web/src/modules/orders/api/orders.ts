import { keepPreviousData, useMutation, useQuery, useQueryClient } from '@tanstack/vue-query'
import type { MaybeRefOrGetter } from 'vue'
import { toValue } from 'vue'

import { request } from '@/shared/api/http'
import type { order } from '@/shared/api/types'

/** An order as `order` returns it (`GET /api/orders`, `POST /api/orders`, ...). */
export type Order = order.components['schemas']['OrderResponse']
export type OrderStatus = Order['status']
export type OrderPage = order.components['schemas']['PageResponseOrderResponse']
export type OrderDetail = order.components['schemas']['OrderDetailResponse']
export type OrderFill = order.components['schemas']['OrderFillResponse']
export type PlaceOrderRequest = order.components['schemas']['PlaceOrderRequest']

/** Statuses of an order that is not final yet: the open orders list (design.md 5.3.1). */
export const OPEN_STATUSES: readonly OrderStatus[] = [
  'NEW',
  'FUNDS_FROZEN',
  'SUBMITTING',
  'UNKNOWN',
  'ACCEPTED',
  'PARTIALLY_FILLED',
  'CANCEL_REQUESTED',
]

/** Final statuses (the history page filters by these as well). */
export const FINAL_STATUSES: readonly OrderStatus[] = [
  'FILLED',
  'CANCELED',
  'EXPIRED',
  'REJECTED',
  'REJECTED_LOCAL',
]

/** Only these can be canceled (P5-T08); others answer 409 ORDER_NOT_CANCELABLE. */
export function isCancelable(status: OrderStatus): boolean {
  return status === 'ACCEPTED' || status === 'PARTIALLY_FILLED'
}

/** Every order query starts with this key, so one invalidation refreshes them all. */
export const ORDERS_QUERY_KEY = ['orders'] as const

/** The open orders list shows at most this many (the newest). */
export const OPEN_ORDERS_SIZE = 50
export const HISTORY_PAGE_SIZE = 20

export interface OrderFilter {
  statuses: readonly OrderStatus[]
  symbol: string | null
}

function listPath(filter: OrderFilter, page: number, size: number): string {
  const params = new URLSearchParams()
  for (const status of filter.statuses) params.append('status', status)
  if (filter.symbol) params.set('symbol', filter.symbol)
  params.set('page', String(page))
  params.set('size', String(size))
  return `/api/orders?${params.toString()}`
}

/** The user's orders, newest first (`GET /api/orders`, P5-T08). */
export function useOrdersQuery(
  filter: MaybeRefOrGetter<OrderFilter>,
  page: MaybeRefOrGetter<number>,
  size: number = HISTORY_PAGE_SIZE,
) {
  return useQuery({
    queryKey: [...ORDERS_QUERY_KEY, 'list', () => toValue(filter), () => toValue(page), size],
    queryFn: ({ signal }) =>
      request<OrderPage>(listPath(toValue(filter), toValue(page), size), { signal }),
    placeholderData: keepPreviousData,
  })
}

/** One order with its fills (`GET /api/orders/{id}`); nothing is loaded while the id is null. */
export function useOrderDetailQuery(orderId: MaybeRefOrGetter<number | null>) {
  return useQuery({
    queryKey: [...ORDERS_QUERY_KEY, 'detail', () => toValue(orderId)],
    queryFn: ({ signal }) => request<OrderDetail>(`/api/orders/${toValue(orderId)}`, { signal }),
    enabled: () => toValue(orderId) !== null,
  })
}

/**
 * `POST /api/orders` with an `Idempotency-Key`: the caller keeps one key per order it means to
 * place, so a repeated click or a retry after a lost response returns the same order (design.md
 * 5.3.2). The answer is always the order; a refusal is `REJECTED_LOCAL` with `rejectReason`.
 */
export function usePlaceOrder() {
  const queryClient = useQueryClient()
  return useMutation({
    mutationFn: ({ body, key }: { body: PlaceOrderRequest; key: string }) =>
      request<Order>('/api/orders', {
        method: 'POST',
        body,
        headers: { 'Idempotency-Key': key },
      }),
    onSettled: () => queryClient.invalidateQueries({ queryKey: ORDERS_QUERY_KEY }),
  })
}

/** `DELETE /api/orders/{id}`: 202 with the order, usually `CANCEL_REQUESTED`. */
export function useCancelOrder() {
  const queryClient = useQueryClient()
  return useMutation({
    mutationFn: (orderId: number) => request<Order>(`/api/orders/${orderId}`, { method: 'DELETE' }),
    onSettled: () => queryClient.invalidateQueries({ queryKey: ORDERS_QUERY_KEY }),
  })
}
