import { randomBytes } from 'node:crypto'
import { existsSync, readFileSync } from 'node:fs'
import { resolve } from 'node:path'

import type { Page } from '@playwright/test'

/** A new Keycloak user per run, `e2e-<random>` (cleared with `scripts/dev.sh reset`). */
export function newUser() {
  const id = `${Date.now().toString(36)}${randomBytes(3).toString('hex')}`
  return {
    username: `e2e-${id}`,
    email: `e2e-${id}@example.com`,
    // Random per run; only lives in this test.
    password: `Pw-${randomBytes(12).toString('base64url')}`,
  }
}

/**
 * How long a step may wait for the first BTC/USD trade price (Redis `md:last`, written only when a
 * trade arrives). On a freshly started stack alpaca-mock's default recording has no BTC/USD trade
 * for about 72 seconds, after waiting up to a minute to align its start (`mock.replay.align-start`,
 * docs/alpaca-mock/replay-format.md); until then the home page shows no price and the grid strategy
 * does not lay out its levels. On a warm stack the price is already there and nothing waits.
 */
export const FIRST_TRADE_TIMEOUT = 150_000

/** The Keycloak login page: localhost:8180 (Compose) or https://localhost:8443/auth (k3d, E2E_BASE_URL). */
export const KEYCLOAK_AUTH = /\/realms\/crypto-trading\/protocol\/openid-connect\/auth/

export async function registerInKeycloak(page: Page, user: ReturnType<typeof newUser>) {
  await page.locator('a[href*="login-actions/registration"]').click()
  await page.locator('#username').fill(user.username)
  await page.locator('#password').fill(user.password)
  await page.locator('#password-confirm').fill(user.password)
  await page.locator('#email').fill(user.email)
  await page.locator('#firstName').fill('E2E')
  await page.locator('#lastName').fill('Tester')
  await page.locator('input[type="submit"], button[type="submit"]').click()
}

/**
 * The dev admin from the realm file (`admin`, roles admin + user); its password is
 * `KEYCLOAK_DEV_ADMIN_PASSWORD` from the environment or the repository's `.env.local`.
 */
export function devAdmin() {
  const key = 'KEYCLOAK_DEV_ADMIN_PASSWORD'
  let password = process.env[key]
  if (!password) {
    const envFile = resolve(import.meta.dirname, '../../.env.local')
    const line = existsSync(envFile)
      ? readFileSync(envFile, 'utf8')
          .split('\n')
          .find((entry) => entry.startsWith(`${key}=`))
      : undefined
    password = line?.slice(key.length + 1).replace(/^["']|["']$/g, '')
  }
  if (!password) throw new Error(`${key} is not set (environment or .env.local)`)
  return { username: 'admin', password }
}

/** Signs in on the Keycloak login page with an existing user. */
export async function signInToKeycloak(page: Page, user: { username: string; password: string }) {
  await page.locator('#username').fill(user.username)
  await page.locator('#password').fill(user.password)
  await page.locator('#kc-login').click()
}
