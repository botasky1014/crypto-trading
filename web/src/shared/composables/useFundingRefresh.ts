import { useQueryClient } from '@tanstack/vue-query'
import Decimal from 'decimal.js'
import { onScopeDispose, watch } from 'vue'

import { type FundingStatus, ME_QUERY_KEY } from '@/shared/api/me'

import { type BalanceData, useMarketChannel } from './useMarketStream'

export interface FundingRefreshOptions {
  /** Delay between refetches of `/api/me`; default 2 s. */
  interval?: number
  /** Refetches after one top-up at most; default 5. */
  attempts?: number
}

/**
 * Clears the "platform funds are short" notice after an administrator's top-up (P4-T06, P4-T09):
 * while the status is INSUFFICIENT_PLATFORM_FUNDS, a pushed USD balance above zero refetches
 * `/api/me`. account updates the status from ledger.events on its own, maybe a moment after the
 * push, so it refetches a few times until the status changes.
 */
export function useFundingRefresh(
  status: () => FundingStatus | undefined,
  options: FundingRefreshOptions = {},
) {
  const queryClient = useQueryClient()
  const interval = options.interval ?? 2_000
  const attempts = options.attempts ?? 5
  let timer: ReturnType<typeof setTimeout> | undefined

  const changes = useMarketChannel<BalanceData[]>(() =>
    status() === 'INSUFFICIENT_PLATFORM_FUNDS' ? 'user:balances' : null,
  )

  function refresh(left: number) {
    clearTimeout(timer)
    timer = undefined
    void queryClient.invalidateQueries({ queryKey: ME_QUERY_KEY }).then(() => {
      if (left > 1 && status() === 'INSUFFICIENT_PLATFORM_FUNDS') {
        timer = setTimeout(() => refresh(left - 1), interval)
      }
    })
  }

  watch(changes, (items) => {
    const toppedUp = items?.some(
      (item) => item.asset === 'USD' && new Decimal(item.available).gt(0),
    )
    if (toppedUp) refresh(attempts)
  })

  onScopeDispose(() => clearTimeout(timer))
}
