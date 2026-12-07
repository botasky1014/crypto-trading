/**
 * Realm roles in a Keycloak access token (`realm_access.roles`, scope `roles`). Only decides what the UI shows:
 * the token is not verified here, the services check it on every request (design.md 8.2).
 */
export function realmRoles(accessToken: string | null | undefined): string[] {
  const payload = accessToken?.split('.')[1]
  if (!payload) return []
  try {
    const base64 = payload.replace(/-/g, '+').replace(/_/g, '/')
    const json = new TextDecoder().decode(
      Uint8Array.from(atob(base64.padEnd(Math.ceil(base64.length / 4) * 4, '=')), (c) =>
        c.charCodeAt(0),
      ),
    )
    const roles = (JSON.parse(json) as { realm_access?: { roles?: unknown } }).realm_access?.roles
    return Array.isArray(roles)
      ? roles.filter((role): role is string => typeof role === 'string')
      : []
  } catch {
    return []
  }
}
