import { useMutation, useQueryClient } from '@tanstack/vue-query'

import type { Me, Preferences } from '@/shared/api/me'
import { ME_QUERY_KEY, putPreferences } from '@/shared/api/me'
import { usePreferencesStore } from '@/shared/stores/preferences'

/**
 * Saves the preferences. The change shows at once (optimistic) and is rolled back if the server
 * rejects it. Changes run one after another (shared scope), so quick clicks do not race each other
 * into an optimistic-lock conflict.
 */
export function useUpdatePreferences() {
  const queryClient = useQueryClient()
  const store = usePreferencesStore()

  return useMutation({
    scope: { id: 'preferences' },
    mutationFn: putPreferences,
    onMutate: (next: Preferences) => {
      const previous = { ...store.preferences }
      store.set(next)
      return { previous }
    },
    onError: (_error, _next, context) => {
      if (context) store.set(context.previous)
    },
    onSuccess: (saved) => {
      store.set(saved)
      queryClient.setQueryData<Me>(ME_QUERY_KEY, (me) => (me ? { ...me, preferences: saved } : me))
    },
  })
}
