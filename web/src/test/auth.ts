import type { User } from 'oidc-client-ts'

import { useAuthStore } from '@/shared/stores/auth'

/** Puts a signed-in user into the auth store (no Keycloak involved). */
export function signIn(username = 'alice') {
  const auth = useAuthStore()
  auth.user = {
    expired: false,
    access_token: 'test-token',
    profile: { sub: 'sub-1', preferred_username: username },
  } as unknown as User
  return auth
}
