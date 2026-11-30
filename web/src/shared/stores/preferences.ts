import { usePreferredDark, usePreferredLanguages, useStorage } from '@vueuse/core'
import { defineStore } from 'pinia'
import { computed } from 'vue'

import type { Preferences } from '@/shared/api/me'
import { type AppLocale, detectBrowserLocale } from '@/locales'

export const DEFAULT_PREFERENCES: Preferences = {
  language: null,
  theme: null,
  priceColor: 'RED_UP',
}

/** Last known preferences, so a reload shows the right language and theme before /api/me answers. */
export const PREFERENCES_STORAGE_KEY = 'crypto-trading.preferences'

/**
 * The user's UI preferences (design.md 12.2 / 12.4). The server (`/api/me/preferences`) is the
 * source of truth after sign-in; this store holds the current values and what they resolve to.
 */
export const usePreferencesStore = defineStore('preferences', () => {
  const preferences = useStorage<Preferences>(
    PREFERENCES_STORAGE_KEY,
    { ...DEFAULT_PREFERENCES },
    localStorage,
    { mergeDefaults: true },
  )
  const browserLanguages = usePreferredLanguages()
  const systemDark = usePreferredDark()

  /** Chosen language, else the browser's. */
  const locale = computed<AppLocale>(
    () => preferences.value.language ?? detectBrowserLocale(browserLanguages.value),
  )
  /** Chosen theme, else the system's. */
  const dark = computed(() =>
    preferences.value.theme === null ? systemDark.value : preferences.value.theme === 'DARK',
  )

  function set(next: Preferences) {
    preferences.value = { ...next }
  }

  return { preferences, locale, dark, set }
})
