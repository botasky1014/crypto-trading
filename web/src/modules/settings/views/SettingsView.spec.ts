import { flushPromises } from '@vue/test-utils'
import { http, HttpResponse } from 'msw'
import zhCN from '@/locales/zh-CN.json'
import { describe, expect, it, vi } from 'vitest'

import type { Preferences } from '@/shared/api/me'
import { useApplyPreferences } from '@/shared/composables/useApplyPreferences'
import { usePreferencesStore } from '@/shared/stores/preferences'
import { signIn } from '@/test/auth'
import { render } from '@/test/render'
import { API, sampleMe, server } from '@/test/server'

import SettingsView from './SettingsView.vue'

/** The settings page with the preferences applied to the document, as in App.vue. */
const Page = {
  components: { SettingsView },
  setup() {
    useApplyPreferences()
  },
  template: '<SettingsView />',
}

async function renderPage(locale: 'en-US' | 'zh-CN' = 'en-US') {
  const result = await render(Page, { locale, path: '/' })
  signIn()
  await flushPromises()
  return result
}

function radio(wrapper: Awaited<ReturnType<typeof render>>['wrapper'], id: string) {
  return wrapper.get(`#${id}`)
}

describe('SettingsView', () => {
  it('shows the profile from /api/me', async () => {
    const { wrapper } = await renderPage()

    expect(wrapper.get('[data-testid="profile-username"]').text()).toBe('alice')
    expect(wrapper.get('[data-testid="profile-email"]').text()).toBe('alice@example.com')
    expect(wrapper.text()).toContain('8d3c5a4e-0b7f-4c1e-9a8b-2f6d1e0c3b4a')
    expect(wrapper.text()).toContain('Active')
  })

  it('shows red up / green down by default', async () => {
    const { wrapper } = await renderPage()

    expect(radio(wrapper, 'price-color-RED_UP').attributes('data-state')).toBe('checked')
    expect(radio(wrapper, 'language-FOLLOW').attributes('data-state')).toBe('checked')
    expect(radio(wrapper, 'theme-FOLLOW').attributes('data-state')).toBe('checked')
    expect(document.documentElement.dataset.priceColor).toBe('red-up')
  })

  it('saves a change to the server and applies it at once', async () => {
    const saved: Preferences[] = []
    server.use(
      http.put(`${API}/api/me/preferences`, async ({ request }) => {
        const body = (await request.json()) as Preferences
        saved.push(body)
        return HttpResponse.json(body)
      }),
    )
    const { wrapper } = await renderPage()

    await radio(wrapper, 'theme-DARK').trigger('click')
    await flushPromises()
    await radio(wrapper, 'price-color-GREEN_UP').trigger('click')
    await flushPromises()

    expect(saved).toEqual([
      { language: null, theme: 'DARK', priceColor: 'RED_UP' },
      { language: null, theme: 'DARK', priceColor: 'GREEN_UP' },
    ])
    expect(document.documentElement.classList.contains('dark')).toBe(true)
    expect(document.documentElement.dataset.priceColor).toBe('green-up')
    expect(wrapper.text()).toContain('Saved')
  })

  it('switches the whole page to the chosen language', async () => {
    const { wrapper } = await renderPage('en-US')

    await radio(wrapper, 'language-zh-CN').trigger('click')
    await flushPromises()

    expect(wrapper.get('h1').text()).toBe(zhCN.pages.settings)
    expect(wrapper.text()).toContain(zhCN.settings.priceColor.label)
    expect(document.documentElement.lang).toBe('zh-CN')
  })

  it('rolls back and explains when saving fails', async () => {
    server.use(
      http.put(`${API}/api/me/preferences`, () =>
        HttpResponse.json(
          { code: 'TOO_MANY_REQUESTS', status: 429, traceId: 'trace-429' },
          { status: 429 },
        ),
      ),
    )
    const { wrapper } = await renderPage()

    await radio(wrapper, 'theme-DARK').trigger('click')
    await flushPromises()

    expect(usePreferencesStore().preferences.theme).toBeNull()
    expect(wrapper.get('[role="alert"]').text()).toContain('Too many requests')
  })

  it('shows the server preferences of a returning user', async () => {
    server.use(
      http.get(`${API}/api/me`, () =>
        HttpResponse.json(sampleMe({ language: 'en-US', theme: 'DARK', priceColor: 'GREEN_UP' })),
      ),
    )
    const { wrapper } = await renderPage()
    // App.vue copies the server preferences into the store; the page shows the store.
    usePreferencesStore().set({ language: 'en-US', theme: 'DARK', priceColor: 'GREEN_UP' })
    await flushPromises()

    expect(radio(wrapper, 'theme-DARK').attributes('data-state')).toBe('checked')
    expect(radio(wrapper, 'price-color-GREEN_UP').attributes('data-state')).toBe('checked')
  })

  it('shows a translated error when the profile cannot be loaded', async () => {
    server.use(http.get(`${API}/api/me`, () => HttpResponse.error()))
    // No language chosen yet: the page follows the browser, here a Chinese one.
    vi.spyOn(navigator, 'languages', 'get').mockReturnValue(['zh-CN'])
    const { wrapper } = await renderPage('zh-CN')

    expect(wrapper.get('[role="alert"]').text()).toContain(zhCN.errors.NETWORK_ERROR)
  })
})
