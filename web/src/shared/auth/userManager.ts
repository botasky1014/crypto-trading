import { UserManager, WebStorageStateStore } from 'oidc-client-ts'

/**
 * OIDC client for Keycloak (design.md 8.2): public client `web`, authorization code flow with PKCE
 * (oidc-client-ts always uses PKCE for the code flow). Tokens stay in sessionStorage, i.e. in this
 * browser tab. The access token (5 minutes) is renewed in the background with the refresh token
 * before it expires.
 *
 * The authority may be a path (image for Kubernetes, `.env.k8s`): it is then resolved against the page's origin.
 */
export function createUserManager(origin: string = window.location.origin): UserManager {
  return new UserManager({
    authority: new URL(import.meta.env.VITE_OIDC_AUTHORITY, origin).href,
    client_id: import.meta.env.VITE_OIDC_CLIENT_ID,
    redirect_uri: `${origin}/callback`,
    post_logout_redirect_uri: `${origin}/`,
    response_type: 'code',
    scope: 'openid profile email',
    automaticSilentRenew: true,
    // Renewal uses the refresh token; no hidden iframe, no check-session iframe (third-party
    // cookies are blocked by most browsers anyway).
    monitorSession: false,
    loadUserInfo: false,
    userStore: new WebStorageStateStore({ store: window.sessionStorage }),
  })
}
