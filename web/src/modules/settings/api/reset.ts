import { keepPreviousData, useMutation, useQuery, useQueryClient } from '@tanstack/vue-query'
import type { MaybeRefOrGetter } from 'vue'
import { toValue } from 'vue'

import { request } from '@/shared/api/http'
import type { account, auditService } from '@/shared/api/types'

// Types generated from the OpenAPI documents of account and audit-service (`pnpm gen:api`).
type AccountSchemas = account.components['schemas']
type AuditSchemas = auditService.components['schemas']

/** A self-service reset (design.md 5.1.2, P6-T07). */
export type Reset = AccountSchemas['ResetResponse']
export type ResetStep = Reset['step']
/** The latest reset and when the next one is allowed (null: now). */
export type ResetInfo = AccountSchemas['ResetInfoResponse']
/** An audit record (audit-service). */
export type AuditLog = AuditSchemas['AuditLogView']
export type AuditLogPage = AuditSchemas['PageResponseAuditLogView']

/** The steps of a reset in order, as the progress shows them (DONE is not a step). */
export const RESET_STEPS: readonly ResetStep[] = [
  'SET_STATUS',
  'CANCEL_ORDERS',
  'SELL_ASSETS',
  'LEDGER_RESET',
  'PAUSE_STRATEGIES',
  'FINISH',
]

/** Polling interval while a reset runs. */
export const RESET_POLL_INTERVAL = 2_000
/** Rows per page of "my activity". */
export const ACTIVITY_PAGE_SIZE = 10

export const RESET_QUERY_KEY = ['me', 'reset'] as const
export const ACTIVITY_QUERY_KEY = ['me', 'activity'] as const

/** `GET /api/me/reset`; polled while the reset runs. */
export function useResetInfo(pollInterval: number = RESET_POLL_INTERVAL) {
  return useQuery({
    queryKey: RESET_QUERY_KEY,
    queryFn: ({ signal }) => request<ResetInfo>('/api/me/reset', { signal }),
    refetchInterval: (query) =>
      query.state.data?.latest?.status === 'RUNNING' ? pollInterval : false,
  })
}

/**
 * `POST /api/me/reset` (202, the reset runs in the background). Afterwards (also after a refusal
 * such as RESET_TOO_SOON) the reset info is read again for the next allowed time.
 */
export function useStartReset() {
  const queryClient = useQueryClient()
  return useMutation({
    mutationFn: () => request<Reset>('/api/me/reset', { method: 'POST' }),
    onSuccess: (reset) =>
      queryClient.setQueryData<ResetInfo>(RESET_QUERY_KEY, (info) => ({
        latest: reset,
        nextAvailableAt: info?.nextAvailableAt ?? null,
      })),
    onSettled: () => queryClient.invalidateQueries({ queryKey: RESET_QUERY_KEY }),
  })
}

/** `GET /api/me/activity`: audit records the user made or that were made for them, newest first. */
export function useActivity(page: MaybeRefOrGetter<number>) {
  return useQuery({
    queryKey: [...ACTIVITY_QUERY_KEY, () => toValue(page)],
    queryFn: ({ signal }) => {
      const query = new URLSearchParams({
        page: String(toValue(page)),
        size: String(ACTIVITY_PAGE_SIZE),
      })
      return request<AuditLogPage>(`/api/me/activity?${query}`, { signal })
    },
    placeholderData: keepPreviousData,
  })
}
