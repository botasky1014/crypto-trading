import { watchEffect } from 'vue'
import { useI18n } from 'vue-i18n'

import { usePreferencesStore } from '@/shared/stores/preferences'

/**
 * Applies the resolved preferences to the page: UI language (vue-i18n and `<html lang>`), the
 * `dark` class for the theme, and `data-price-color` for rising / falling colors (tokens.css).
 */
export function useApplyPreferences(root: HTMLElement = document.documentElement) {
  const preferences = usePreferencesStore()
  const { locale } = useI18n({ useScope: 'global' })

  watchEffect(() => {
    locale.value = preferences.locale
    root.lang = preferences.locale
    root.classList.toggle('dark', preferences.dark)
    root.dataset.priceColor =
      preferences.preferences.priceColor === 'GREEN_UP' ? 'green-up' : 'red-up'
  })
}
