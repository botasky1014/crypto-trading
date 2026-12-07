import type { User, UserManager } from 'oidc-client-ts'
import { defineStore } from 'pinia'
import { computed, shallowRef } from 'vue'

import { setTokenSource } from '@/shared/api/http'
import { realmRoles } from '@/shared/auth/jwt'
import { keycloakLocale } from '@/locales'

import { usePreferencesStore } from './preferences'

interface LoginState {
  returnTo: string
}

/**
 * Sign-in state. {@link init} must run once before the app mounts (main.ts) with the
 * {@link UserManager}; it also connects the HTTP client to the tokens.
 */
export const useAuthStore = defineStore('auth', () => {
  let manager: UserManager | null = null
  const user = shallowRef<User | null>(null)

  const isAuthenticated = computed(() => user.value !== null && !user.value.expired)
  const username = computed(
    () => (user.value?.profile.preferred_username as string | undefined) ?? null,
  )
  /** Realm roles of the signed-in user; `admin` sees the administration pages (design.md 8.1). */
  const roles = computed(() => (isAuthenticated.value ? realmRoles(user.value?.access_token) : []))
  const isAdmin = computed(() => roles.value.includes('admin'))

  function requireManager(): UserManager {
    if (!manager) throw new Error('Auth store is not initialized')
    return manager
  }

  async function init(userManager: UserManager) {
    manager = userManager
    userManager.events.addUserLoaded((loaded) => {
      user.value = loaded
    })
    userManager.events.addUserUnloaded(() => {
      user.value = null
    })
    // Renewal failed (e.g. the Keycloak session ended): treat as signed out.
    userManager.events.addSilentRenewError(() => {
      user.value = null
    })
    const stored = await userManager.getUser()
    user.value = stored && !stored.expired ? stored : null
    if (stored && stored.expired && stored.refresh_token) {
      await renew()
    }
    setTokenSource({
      accessToken: async () => (isAuthenticated.value ? user.value!.access_token : null),
      renew: async () => (await renew())?.access_token ?? null,
    })
  }

  /** Redirects to the Keycloak login page, in the current UI language. */
  async function login(returnTo = '/') {
    const preferences = usePreferencesStore()
    await requireManager().signinRedirect({
      state: { returnTo } satisfies LoginState,
      ui_locales: keycloakLocale(preferences.locale),
    })
  }

  /** Handles the redirect back from Keycloak; returns where the user wanted to go. */
  async function completeLogin(): Promise<string> {
    const signedIn = await requireManager().signinRedirectCallback()
    user.value = signedIn
    const state = signedIn.state as LoginState | undefined
    return state?.returnTo?.startsWith('/') ? state.returnTo : '/'
  }

  async function renew(): Promise<User | null> {
    try {
      const renewed = await requireManager().signinSilent()
      user.value = renewed
      return renewed
    } catch {
      user.value = null
      await requireManager().removeUser()
      return null
    }
  }

  /**
   * Ends the Keycloak session and comes back to the home page. The preferences stay, so the
   * signed-out pages and the next login page keep the language the user chose.
   */
  async function logout() {
    const preferences = usePreferencesStore()
    const idTokenHint = user.value?.id_token
    const uiLocales = keycloakLocale(preferences.locale)
    user.value = null
    await requireManager().signoutRedirect({
      id_token_hint: idTokenHint,
      extraQueryParams: { ui_locales: uiLocales },
    })
  }

  return {
    user,
    isAuthenticated,
    username,
    roles,
    isAdmin,
    init,
    login,
    completeLogin,
    renew,
    logout,
  }
})
