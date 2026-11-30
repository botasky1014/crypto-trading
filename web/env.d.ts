/// <reference types="vite/client" />

interface ImportMetaEnv {
  /** Gateway base URL; every API call goes through it (design.md 8.2). */
  readonly VITE_API_BASE_URL: string
  /** Keycloak realm URL, i.e. the OIDC issuer. */
  readonly VITE_OIDC_AUTHORITY: string
  /** Public client `web` (authorization code + PKCE). */
  readonly VITE_OIDC_CLIENT_ID: string
}

interface ImportMeta {
  readonly env: ImportMetaEnv
}
