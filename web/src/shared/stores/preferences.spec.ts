import { mount } from '@vue/test-utils'
import { createPinia, setActivePinia } from 'pinia'
import { beforeEach, describe, expect, it, vi } from 'vitest'
import { defineComponent, nextTick } from 'vue'

import { createAppI18n } from '@/locales'
import { useApplyPreferences } from '@/shared/composables/useApplyPreferences'

import { PREFERENCES_STORAGE_KEY, usePreferencesStore } from './preferences'

function mockBrowser(languages: string[], dark: boolean) {
  vi.spyOn(navigator, 'languages', 'get').mockReturnValue(languages)
  // jsdom has no matchMedia.
  vi.stubGlobal(
    'matchMedia',
    (query: string) =>
      ({
        matches: query.includes('dark') ? dark : false,
        media: query,
        addEventListener: () => {},
        removeEventListener: () => {},
      }) as unknown as MediaQueryList,
  )
}

describe('preferences store', () => {
  beforeEach(() => setActivePinia(createPinia()))

  it('follows the browser language and system theme while nothing is chosen', () => {
    mockBrowser(['zh-CN', 'en'], true)
    const store = usePreferencesStore()

    expect(store.preferences).toEqual({ language: null, theme: null, priceColor: 'RED_UP' })
    expect(store.locale).toBe('zh-CN')
    expect(store.dark).toBe(true)
  })

  it('uses the chosen values over the browser and system', () => {
    mockBrowser(['zh-CN'], true)
    const store = usePreferencesStore()

    store.set({ language: 'en-US', theme: 'LIGHT', priceColor: 'GREEN_UP' })

    expect(store.locale).toBe('en-US')
    expect(store.dark).toBe(false)
  })

  it('keeps the last values for the next page load', async () => {
    mockBrowser(['en'], false)
    usePreferencesStore().set({ language: 'zh-CN', theme: 'DARK', priceColor: 'GREEN_UP' })
    await nextTick()

    expect(JSON.parse(localStorage.getItem(PREFERENCES_STORAGE_KEY) ?? '{}')).toEqual({
      language: 'zh-CN',
      theme: 'DARK',
      priceColor: 'GREEN_UP',
    })
    setActivePinia(createPinia())
    expect(usePreferencesStore().locale).toBe('zh-CN')
  })
})

describe('useApplyPreferences', () => {
  it('sets the language, theme class and price colors on the page', async () => {
    mockBrowser(['en'], false)
    const pinia = createPinia()
    setActivePinia(pinia)
    const i18n = createAppI18n('en-US')
    mount(
      defineComponent({
        setup() {
          useApplyPreferences()
          return () => null
        },
      }),
      { global: { plugins: [pinia, i18n] } },
    )
    const root = document.documentElement
    expect(root.dataset.priceColor).toBe('red-up')
    expect(root.classList.contains('dark')).toBe(false)

    usePreferencesStore().set({ language: 'zh-CN', theme: 'DARK', priceColor: 'GREEN_UP' })
    await nextTick()

    expect(i18n.global.locale.value).toBe('zh-CN')
    expect(root.lang).toBe('zh-CN')
    expect(root.classList.contains('dark')).toBe(true)
    expect(root.dataset.priceColor).toBe('green-up')
  })
})
