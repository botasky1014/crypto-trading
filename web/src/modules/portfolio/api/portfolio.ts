import { useQuery, useQueryClient } from '@tanstack/vue-query'
import { watch } from 'vue'

import { request } from '@/shared/api/http'
import type { ledger } from '@/shared/api/types'
import { compareAssets } from '@/shared/utils/assets'
import { type BalanceData, useMarketChannel } from '@/shared/composables/useMarketStream'

/** One asset of the user's balances (`GET /api/balances`, ledger). */
export type Balance = ledger.components['schemas']['BalanceResponse']

export const BALANCES_QUERY_KEY = ['ledger', 'balances'] as const

/** USD first, then by asset name. */
function byAsset(a: Balance, b: Balance): number {
  return compareAssets(a.asset, b.asset)
}

/** The balances with the pushed changes applied (each change is the asset's new balance). */
export function applyBalanceChanges(current: Balance[], changes: BalanceData[]): Balance[] {
  const byName = new Map(current.map((balance) => [balance.asset, balance]))
  for (const change of changes) {
    byName.set(change.asset, {
      asset: change.asset,
      available: change.available,
      frozen: change.frozen,
    })
  }
  return [...byName.values()].sort(byAsset)
}

/**
 * The user's balances, kept current by `user:balances` (design.md 7.3): every pushed change is
 * written into the query cache, so the list updates without a refetch.
 */
export function useBalances() {
  const queryClient = useQueryClient()
  const query = useQuery({
    queryKey: BALANCES_QUERY_KEY,
    queryFn: async ({ signal }) =>
      (await request<Balance[]>('/api/balances', { signal })).sort(byAsset),
  })
  const changes = useMarketChannel<BalanceData[]>('user:balances')
  watch(changes, (items) => {
    if (!items?.length) return
    queryClient.setQueryData<Balance[]>(BALANCES_QUERY_KEY, (current) =>
      applyBalanceChanges(current ?? [], items),
    )
  })
  return query
}
