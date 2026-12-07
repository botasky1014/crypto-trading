import type { User } from 'oidc-client-ts'

import { useAuthStore } from '@/shared/stores/auth'

function base64Url(value: object): string {
  const bytes = new TextEncoder().encode(JSON.stringify(value))
  return btoa(String.fromCharCode(...bytes))
    .replace(/\+/g, '-')
    .replace(/\//g, '_')
    .replace(/=+$/, '')
}

/** An unsigned JWT with the given realm roles, shaped like Keycloak's access token. */
export function fakeAccessToken(roles: string[] = ['user']): string {
  return `${base64Url({ alg: 'none' })}.${base64Url({ sub: 'sub-1', realm_access: { roles } })}.sig`
}

/** Puts a signed-in user into the auth store (no Keycloak involved); `roles` are its realm roles. */
export function signIn(username = 'alice', roles: string[] = ['user']) {
  const auth = useAuthStore()
  auth.user = {
    expired: false,
    access_token: fakeAccessToken(roles),
    profile: { sub: 'sub-1', preferred_username: username },
  } as unknown as User
  return auth
}
