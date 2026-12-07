import { keepPreviousData, useMutation, useQuery, useQueryClient } from '@tanstack/vue-query'
import type { MaybeRefOrGetter } from 'vue'
import { toValue } from 'vue'

import { request } from '@/shared/api/http'
import type { ledger } from '@/shared/api/types'

// Types generated from ledger's OpenAPI document (`pnpm gen:api`).
type Schemas = ledger.components['schemas']

export type PlatformOverview = Schemas['PlatformOverview']
export type PlatformAsset = Schemas['PlatformAsset']
export type ReconcileDiff = Schemas['ReconcileDiffView']
export type ReconcileDiffStatus = ReconcileDiff['status']
export type ReconcileDiffPage = Schemas['PageResponseReconcileDiffView']
export type ReconcileRun = Schemas['ReconcileRunView']
export type AllocateFundsRequest = Schemas['AllocateFundsRequest']
export type AllocateFundsResponse = Schemas['AllocateFundsResponse']

/** Rows per page of the reconciliation differences. */
export const DIFFS_PAGE_SIZE = 10

const PLATFORM_KEY = ['admin', 'platform'] as const
const DIFFS_KEY = ['admin', 'reconcile-diffs'] as const

/** PLATFORM's funds, what the users hold, openings left and the reconciliation state. */
export function usePlatformQuery() {
  return useQuery({
    queryKey: PLATFORM_KEY,
    queryFn: ({ signal }) => request<PlatformOverview>('/api/admin/platform', { signal }),
  })
}

/** Reconciliation differences, newest first; `null` status lists every state. */
export function useReconcileDiffsQuery(
  status: MaybeRefOrGetter<ReconcileDiffStatus | null>,
  page: MaybeRefOrGetter<number>,
) {
  return useQuery({
    queryKey: [...DIFFS_KEY, () => toValue(status), () => toValue(page)],
    queryFn: ({ signal }) => {
      const query = new URLSearchParams({
        page: String(toValue(page)),
        size: String(DIFFS_PAGE_SIZE),
      })
      const filter = toValue(status)
      if (filter) query.set('status', filter)
      return request<ReconcileDiffPage>(`/api/admin/reconcile-diffs?${query}`, { signal })
    },
    placeholderData: keepPreviousData,
  })
}

/** After a change: the overview and the differences are read again. */
function useRefreshAdminData() {
  const queryClient = useQueryClient()
  return () =>
    Promise.all([
      queryClient.invalidateQueries({ queryKey: PLATFORM_KEY }),
      queryClient.invalidateQueries({ queryKey: DIFFS_KEY }),
    ])
}

/** Tops up a user's USD from PLATFORM (`POST /api/admin/users/{id}/funds`, reason required). */
export function useAllocateFunds() {
  const refresh = useRefreshAdminData()
  return useMutation({
    mutationFn: ({ userId, ...body }: AllocateFundsRequest & { userId: string }) =>
      request<AllocateFundsResponse>(`/api/admin/users/${encodeURIComponent(userId)}/funds`, {
        method: 'POST',
        body,
      }),
    onSuccess: () => refresh(),
  })
}

/** Confirms a difference: books it to PLATFORM (`RECONCILE` entry, reason required). */
export function useConfirmDiff() {
  const refresh = useRefreshAdminData()
  return useMutation({
    mutationFn: ({ id, reason }: { id: number; reason: string }) =>
      request<ReconcileDiff>(`/api/admin/reconcile-diffs/${id}/confirm`, {
        method: 'POST',
        body: { reason },
      }),
    onSuccess: () => refresh(),
  })
}

/** Runs the platform reconciliation now. */
export function useRunReconcile() {
  const refresh = useRefreshAdminData()
  return useMutation({
    mutationFn: () => request<ReconcileRun>('/api/admin/reconcile/run', { method: 'POST' }),
    onSuccess: () => refresh(),
  })
}
