import { keepPreviousData, useMutation, useQuery, useQueryClient } from '@tanstack/vue-query'
import type { MaybeRefOrGetter } from 'vue'
import { toValue } from 'vue'

import { request } from '@/shared/api/http'
import type { strategy } from '@/shared/api/types'

/** A strategy instance as `strategy` returns it (design.md 5.7, P7-T04). */
export type Strategy = strategy.components['schemas']['StrategyView']
export type StrategyType = Strategy['type']
export type StrategyStatus = Strategy['status']
export type StrategyTypeInfo = strategy.components['schemas']['StrategyTypeView']
export type CreateStrategyRequest = strategy.components['schemas']['CreateStrategyRequest']
export type Signal = strategy.components['schemas']['SignalView']
export type SignalPage = strategy.components['schemas']['PageResponseSignalView']

/** Every strategy query starts with this key, so one invalidation refreshes them all. */
export const STRATEGIES_QUERY_KEY = ['strategies'] as const

export const SIGNALS_PAGE_SIZE = 10

/** The built-in types and the JSON Schema of their parameters; they hardly change. */
export function useStrategyTypesQuery() {
  return useQuery({
    queryKey: [...STRATEGIES_QUERY_KEY, 'types'],
    queryFn: ({ signal }) => request<StrategyTypeInfo[]>('/api/strategies/types', { signal }),
    staleTime: 10 * 60_000,
  })
}

/** The user's instances, oldest first (deleted ones are not listed). */
export function useStrategiesQuery() {
  return useQuery({
    queryKey: [...STRATEGIES_QUERY_KEY, 'list'],
    queryFn: ({ signal }) => request<Strategy[]>('/api/strategies', { signal }),
    // A running instance's signal count also grows without an order push (signals skipped by
    // the executor, orders rejected locally): read again while one runs.
    refetchInterval: (query) =>
      query.state.data?.some((strategy) => strategy.status === 'RUNNING') ? RUNNING_POLL_MS : false,
  })
}

const RUNNING_POLL_MS = 5_000

/** Signals of one instance, newest first; nothing is loaded while the id is null. */
export function useSignalsQuery(
  strategyId: MaybeRefOrGetter<number | null>,
  page: MaybeRefOrGetter<number>,
) {
  return useQuery({
    queryKey: [...STRATEGIES_QUERY_KEY, 'signals', () => toValue(strategyId), () => toValue(page)],
    queryFn: ({ signal }) =>
      request<SignalPage>(
        `/api/strategies/${toValue(strategyId)}/signals?page=${toValue(page)}&size=${SIGNALS_PAGE_SIZE}`,
        { signal },
      ),
    enabled: () => toValue(strategyId) !== null,
    placeholderData: keepPreviousData,
    // strategy records an order's status on its signal from order.events, possibly just after the
    // push that refreshed this list: read again while an order may still change.
    refetchInterval: (query) =>
      query.state.data?.items.some((signal) => !isFinal(signal.orderStatus))
        ? SIGNAL_POLL_MS
        : false,
  })
}

const SIGNAL_POLL_MS = 3_000

/** Final statuses of a signal's order: order's, and the executor's SKIPPED / INVALID (P7-T09). */
const FINAL_SIGNAL_STATUSES = new Set([
  'FILLED',
  'CANCELED',
  'EXPIRED',
  'REJECTED',
  'REJECTED_LOCAL',
  'SKIPPED',
  'INVALID',
])

function isFinal(status: string | null): boolean {
  return status !== null && FINAL_SIGNAL_STATUSES.has(status)
}

function useStrategyMutation<V, R>(call: (variables: V) => Promise<R>) {
  const queryClient = useQueryClient()
  return useMutation({
    mutationFn: call,
    onSettled: () => queryClient.invalidateQueries({ queryKey: STRATEGIES_QUERY_KEY }),
  })
}

/**
 * `POST /api/strategies`: the new instance is PAUSED. 400 INVALID_STRATEGY_PARAMS carries
 * `errors` (field, rule) in the error's properties ({@link paramErrors}).
 */
export function useCreateStrategy() {
  return useStrategyMutation((body: CreateStrategyRequest) =>
    request<Strategy>('/api/strategies', { method: 'POST', body }),
  )
}

/** `POST /api/strategies/{id}/start`: 409 STRATEGY_LIMIT_REACHED with `limit` at the limit. */
export function useStartStrategy() {
  return useStrategyMutation((id: number) =>
    request<Strategy>(`/api/strategies/${id}/start`, { method: 'POST' }),
  )
}

/** `POST /api/strategies/{id}/pause`: a grid's open orders are canceled afterwards (P7-T08). */
export function usePauseStrategy() {
  return useStrategyMutation((id: number) =>
    request<Strategy>(`/api/strategies/${id}/pause`, { method: 'POST' }),
  )
}

/** `DELETE /api/strategies/{id}`: only while paused (409 STRATEGY_RUNNING otherwise). */
export function useDeleteStrategy() {
  return useStrategyMutation((id: number) =>
    request<void>(`/api/strategies/${id}`, { method: 'DELETE' }),
  )
}
