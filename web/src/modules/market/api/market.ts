import { useQuery } from '@tanstack/vue-query'
import type { MaybeRefOrGetter } from 'vue'
import { toValue } from 'vue'

import { request } from '@/shared/api/http'

import { type Asset, type Bar, type MarketSnapshot, toPathSymbol } from '../types'

/** Default trading pairs in display order, with their precision rules (`GET /api/assets`). */
export function useAssetsQuery(enabled: MaybeRefOrGetter<boolean> = true) {
  return useQuery({
    queryKey: ['market', 'assets'],
    queryFn: ({ signal }) => request<Asset[]>('/api/assets', { signal }),
    enabled: () => toValue(enabled),
    staleTime: 5 * 60_000,
  })
}

/** Last price and 24-hour change, shown until the first ticker arrives. */
export function useSnapshotQuery(symbol: MaybeRefOrGetter<string>) {
  return useQuery({
    queryKey: ['market', 'snapshot', () => toValue(symbol)],
    queryFn: ({ signal }) =>
      request<MarketSnapshot>(`/api/market/${toPathSymbol(toValue(symbol))}/snapshot`, { signal }),
    staleTime: 60_000,
  })
}

/** Points of the 24-hour trend: 15-minute bars. */
export const SPARKLINE_BARS = 96

/** 15-minute bars of the last 24 hours, refreshed every minute. */
export function useSparklineQuery(symbol: MaybeRefOrGetter<string>) {
  return useQuery({
    queryKey: ['market', 'sparkline', () => toValue(symbol)],
    queryFn: ({ signal }) => {
      const from = new Date(Date.now() - 24 * 60 * 60_000).toISOString()
      const params = new URLSearchParams({ tf: '15m', from, limit: String(SPARKLINE_BARS) })
      return request<Bar[]>(
        `/api/market/${toPathSymbol(toValue(symbol))}/bars?${params.toString()}`,
        { signal },
      )
    },
    staleTime: 60_000,
    refetchInterval: 60_000,
  })
}
