import { useQuery } from '@tanstack/vue-query'
import type { MaybeRefOrGetter } from 'vue'
import { toValue } from 'vue'

import { request } from './http'

// Hand-written for now; P1-T06 generates these types from the gateway's OpenAPI documents.

export type Language = 'zh-CN' | 'en-US'
export type Theme = 'LIGHT' | 'DARK'
export type PriceColor = 'RED_UP' | 'GREEN_UP'
export type UserStatus = 'ACTIVE' | 'RESETTING'

/** `null` language / theme: not chosen, follow the browser / system. */
export interface Preferences {
  language: Language | null
  theme: Theme | null
  priceColor: PriceColor
}

export interface Me {
  userId: string
  username: string | null
  email: string | null
  status: UserStatus
  createdAt: string
  preferences: Preferences
}

export const ME_QUERY_KEY = ['me'] as const

export function fetchMe(signal?: AbortSignal): Promise<Me> {
  return request<Me>('/api/me', { signal })
}

export function putPreferences(preferences: Preferences): Promise<Preferences> {
  return request<Preferences>('/api/me/preferences', { method: 'PUT', body: preferences })
}

/** The current user's profile; the first call also creates it (account service). */
export function useMeQuery(enabled: MaybeRefOrGetter<boolean> = true) {
  return useQuery({
    queryKey: ME_QUERY_KEY,
    queryFn: ({ signal }) => fetchMe(signal),
    enabled: () => toValue(enabled),
    staleTime: 60_000,
  })
}
