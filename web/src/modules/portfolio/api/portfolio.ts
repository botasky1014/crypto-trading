import { keepPreviousData, useQuery, useQueryClient } from '@tanstack/vue-query'
import { type MaybeRefOrGetter, onScopeDispose, shallowRef, toValue, watch } from 'vue'

import { request } from '@/shared/api/http'
import type { ledger } from '@/shared/api/types'
import { compareAssets } from '@/shared/utils/assets'
import {
  type BalanceData,
  type TickerData,
  useMarketChannel,
  useMarketStream,
} from '@/shared/composables/useMarketStream'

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

/** `GET /api/portfolio` (ledger read model, design.md 5.4.7). */
export type Portfolio = ledger.components['schemas']['PortfolioResponse']
export type Position = ledger.components['schemas']['PositionView']
/** `GET /api/portfolio/equity`. */
export type EquityCurve = ledger.components['schemas']['EquityCurveResponse']

export const EQUITY_RANGES = ['1d', '7d', '30d'] as const
export type EquityRange = (typeof EQUITY_RANGES)[number]

export const PORTFOLIO_QUERY_KEY = ['ledger', 'portfolio'] as const

/**
 * Time between a balance push and the refetch: ledger's read model consumes the same
 * `ledger.events` as the push, so it is given a moment to catch up.
 */
export const PORTFOLIO_REFRESH_DELAY_MS = 1000

/**
 * Holdings, costs and profit (`GET /api/portfolio`). Refetched shortly after `user:balances`
 * pushes (quantities and costs changed); prices move with the tickers (see `useLivePrices`).
 */
export function usePortfolio() {
  const queryClient = useQueryClient()
  const query = useQuery({
    queryKey: PORTFOLIO_QUERY_KEY,
    queryFn: ({ signal }) => request<Portfolio>('/api/portfolio', { signal }),
  })
  const changes = useMarketChannel<BalanceData[]>('user:balances')
  let timer: ReturnType<typeof setTimeout> | undefined
  watch(changes, (items) => {
    if (!items?.length) return
    clearTimeout(timer)
    timer = setTimeout(
      () => queryClient.invalidateQueries({ queryKey: PORTFOLIO_QUERY_KEY }),
      PORTFOLIO_REFRESH_DELAY_MS,
    )
  })
  onScopeDispose(() => clearTimeout(timer))
  return query
}

/** The hourly equity snapshots of a range and the current equity. */
export function useEquityCurve(range: MaybeRefOrGetter<EquityRange>) {
  return useQuery({
    queryKey: [...PORTFOLIO_QUERY_KEY, 'equity', () => toValue(range)],
    queryFn: ({ signal }) =>
      request<EquityCurve>(`/api/portfolio/equity?range=${toValue(range)}`, { signal }),
    // Keep the shown curve while another range loads.
    placeholderData: keepPreviousData,
  })
}

/**
 * Last trade prices of the given assets in USD from `ticker:<asset>/USD`, keyed by asset; an
 * asset is missing until its ticker has sent a price. Subscriptions follow the asset list.
 */
export function useLivePrices(assets: MaybeRefOrGetter<string[]>) {
  const stream = useMarketStream()
  const prices = shallowRef<Record<string, string>>({})
  const held = new Map<string, () => void>()

  function release(asset: string) {
    held.get(asset)?.()
    held.delete(asset)
    const rest = { ...prices.value }
    delete rest[asset]
    prices.value = rest
  }

  watch(
    () => [...new Set(toValue(assets))].sort().join(','),
    (list) => {
      const wanted = new Set(list ? list.split(',') : [])
      for (const asset of [...held.keys()]) if (!wanted.has(asset)) release(asset)
      for (const asset of wanted) {
        if (held.has(asset)) continue
        const channel = `ticker:${asset}/USD`
        const source = stream.acquire<TickerData>(channel)
        const stop = watch(
          source,
          (ticker) => {
            if (ticker) prices.value = { ...prices.value, [asset]: ticker.p }
          },
          { immediate: true },
        )
        held.set(asset, () => {
          stop()
          stream.release(channel)
        })
      }
    },
    { immediate: true },
  )
  onScopeDispose(() => [...held.keys()].forEach(release))
  return prices
}
