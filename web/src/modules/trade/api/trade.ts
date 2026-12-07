import { useQuery } from '@tanstack/vue-query'
import type { MaybeRefOrGetter } from 'vue'
import { toValue } from 'vue'

import type { Bar } from '@/modules/market/types'
import { toPathSymbol } from '@/modules/market/types'
import { request } from '@/shared/api/http'

import type { Timeframe } from '../types'

/** How many bars the chart loads at first. */
export const HISTORY_BARS = 500

/** The latest bars of a timeframe, oldest first (`GET /api/market/{symbol}/bars`). */
export function useBarsQuery(
  symbol: MaybeRefOrGetter<string>,
  timeframe: MaybeRefOrGetter<Timeframe>,
) {
  return useQuery({
    queryKey: ['market', 'bars', () => toValue(symbol), () => toValue(timeframe)],
    queryFn: ({ signal }) => {
      const params = new URLSearchParams({ tf: toValue(timeframe), limit: String(HISTORY_BARS) })
      return request<Bar[]>(
        `/api/market/${toPathSymbol(toValue(symbol))}/bars?${params.toString()}`,
        { signal },
      )
    },
    // The chart keeps itself current from the stream; history is loaded once per view.
    staleTime: Infinity,
    gcTime: 0,
  })
}
