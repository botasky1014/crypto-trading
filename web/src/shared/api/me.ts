import { useQuery } from '@tanstack/vue-query'
import type { MaybeRefOrGetter } from 'vue'
import { toValue } from 'vue'

import { request } from './http'
import type { account } from './types'

// Types generated from the account service's OpenAPI document (`pnpm gen:api`, types.ts).
type Schemas = account.components['schemas']

/** The current user's profile and preferences (`GET /api/me`). */
export type Me = Schemas['MeResponse']
/** `null` language / theme: not chosen, follow the browser / system. */
export type Preferences = Schemas['PreferencesResponse']
export type UpdatePreferencesRequest = Schemas['UpdatePreferencesRequest']
export type Language = NonNullable<Preferences['language']>
export type Theme = NonNullable<Preferences['theme']>
export type PriceColor = Preferences['priceColor']
export type UserStatus = Me['status']
/** Whether the account got its opening USD; INSUFFICIENT_PLATFORM_FUNDS shows a notice (design.md 5.1.1). */
export type FundingStatus = Me['fundingStatus']

export const ME_QUERY_KEY = ['me'] as const

export function fetchMe(signal?: AbortSignal): Promise<Me> {
  return request<Me>('/api/me', { signal })
}

export function putPreferences(preferences: UpdatePreferencesRequest): Promise<Preferences> {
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
