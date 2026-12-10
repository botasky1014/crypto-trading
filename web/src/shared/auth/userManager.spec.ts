import { afterEach, describe, expect, it, vi } from 'vitest'
import { createUserManager } from './userManager'

describe('createUserManager', () => {
  afterEach(() => {
    vi.unstubAllEnvs()
  })

  it('keeps an absolute authority', () => {
    vi.stubEnv('VITE_OIDC_AUTHORITY', 'http://localhost:8180/realms/crypto-trading')
    const manager = createUserManager('http://localhost:5173')
    expect(manager.settings.authority).toBe('http://localhost:8180/realms/crypto-trading')
    expect(manager.settings.redirect_uri).toBe('http://localhost:5173/callback')
  })

  it('resolves a path authority against the page origin', () => {
    vi.stubEnv('VITE_OIDC_AUTHORITY', '/auth/realms/crypto-trading')
    const manager = createUserManager('https://localhost:8443')
    expect(manager.settings.authority).toBe('https://localhost:8443/auth/realms/crypto-trading')
  })
})
