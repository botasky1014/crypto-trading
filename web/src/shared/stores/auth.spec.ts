import type { User, UserManager } from 'oidc-client-ts'
import { createPinia, setActivePinia } from 'pinia'
import { beforeEach, describe, expect, it, vi } from 'vitest'

import { request } from '@/shared/api/http'
import { API, server } from '@/test/server'
import { http, HttpResponse } from 'msw'

import { useAuthStore } from './auth'
import { usePreferencesStore } from './preferences'

function user(overrides: Partial<User> = {}): User {
  return {
    expired: false,
    access_token: 'access-1',
    refresh_token: 'refresh-1',
    id_token: 'id-1',
    profile: { sub: 'sub-1', preferred_username: 'alice' },
    state: undefined,
    ...overrides,
  } as unknown as User
}

/** A UserManager stand-in with the calls the store makes. */
function fakeManager(stored: User | null = null) {
  return {
    events: {
      addUserLoaded: vi.fn(),
      addUserUnloaded: vi.fn(),
      addSilentRenewError: vi.fn(),
    },
    getUser: vi.fn(async () => stored),
    signinRedirect: vi.fn(async () => {}),
    signinRedirectCallback: vi.fn(async () =>
      user({ state: { returnTo: '/settings' } } as Partial<User>),
    ),
    signinSilent: vi.fn(async () => user({ access_token: 'access-2' })),
    signoutRedirect: vi.fn(async () => {}),
    removeUser: vi.fn(async () => {}),
  }
}

const asManager = (fake: ReturnType<typeof fakeManager>) => fake as unknown as UserManager

describe('auth store', () => {
  beforeEach(() => {
    setActivePinia(createPinia())
    vi.spyOn(navigator, 'languages', 'get').mockReturnValue(['en-US'])
  })

  it('restores the session of this tab', async () => {
    const auth = useAuthStore()
    await auth.init(asManager(fakeManager(user())))

    expect(auth.isAuthenticated).toBe(true)
    expect(auth.username).toBe('alice')
  })

  it('renews an expired session with the refresh token', async () => {
    const manager = fakeManager(user({ expired: true } as Partial<User>))
    const auth = useAuthStore()
    await auth.init(asManager(manager))

    expect(manager.signinSilent).toHaveBeenCalledOnce()
    expect(auth.user?.access_token).toBe('access-2')
  })

  it('connects the HTTP client to the access token', async () => {
    let authorization: string | null = null
    server.use(
      http.get(`${API}/api/me`, ({ request }) => {
        authorization = request.headers.get('Authorization')
        return HttpResponse.json({})
      }),
    )
    await useAuthStore().init(asManager(fakeManager(user())))

    await request('/api/me')

    expect(authorization).toBe('Bearer access-1')
  })

  it('opens the login page in the UI language and remembers the page', async () => {
    const manager = fakeManager()
    const auth = useAuthStore()
    await auth.init(asManager(manager))
    usePreferencesStore().set({ language: 'zh-CN', theme: null, priceColor: 'RED_UP' })

    await auth.login('/orders')

    expect(manager.signinRedirect).toHaveBeenCalledWith({
      state: { returnTo: '/orders' },
      ui_locales: 'zh-CN',
    })
  })

  it('returns to the remembered page after login', async () => {
    const auth = useAuthStore()
    await auth.init(asManager(fakeManager()))

    await expect(auth.completeLogin()).resolves.toBe('/settings')
    expect(auth.isAuthenticated).toBe(true)
  })

  it('is signed out when renewal fails', async () => {
    const manager = fakeManager(user())
    manager.signinSilent.mockRejectedValue(new Error('invalid_grant'))
    const auth = useAuthStore()
    await auth.init(asManager(manager))

    await expect(auth.renew()).resolves.toBeNull()
    expect(auth.isAuthenticated).toBe(false)
    expect(manager.removeUser).toHaveBeenCalled()
  })

  it('signs out at Keycloak and keeps the chosen language', async () => {
    const manager = fakeManager(user())
    const auth = useAuthStore()
    await auth.init(asManager(manager))
    usePreferencesStore().set({ language: 'en-US', theme: 'DARK', priceColor: 'GREEN_UP' })

    await auth.logout()

    expect(auth.isAuthenticated).toBe(false)
    expect(manager.signoutRedirect).toHaveBeenCalledWith({
      id_token_hint: 'id-1',
      extraQueryParams: { ui_locales: 'en' },
    })
    expect(usePreferencesStore().preferences.language).toBe('en-US')
  })
})
