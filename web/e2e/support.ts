import { randomBytes } from 'node:crypto'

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

export const KEYCLOAK_AUTH =
  /localhost:8180\/realms\/crypto-trading\/protocol\/openid-connect\/auth/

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
