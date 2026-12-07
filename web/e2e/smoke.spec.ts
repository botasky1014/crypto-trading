import { randomBytes } from 'node:crypto'

import { expect, type Page, test } from '@playwright/test'

import enUS from '../src/locales/en-US.json' with { type: 'json' }
import zhCN from '../src/locales/zh-CN.json' with { type: 'json' }

/**
 * Smoke test of the main sign-in flow (P1-T07): register a new user in Keycloak, come back signed
 * in with the opening USD (P4-T05), see it on the portfolio page (P4-T09), see live market data on the home page (P3-T09) and the trade page (P3-T10), see the user's
 * email in the settings, switch the language, sign out. Texts come from the
 * locale files, so the test follows copy changes and contains no Chinese itself.
 *
 * Every run registers a new Keycloak user `e2e-<random>` (cleared with `scripts/dev.sh reset`).
 */

function newUser() {
  const id = `${Date.now().toString(36)}${randomBytes(3).toString('hex')}`
  return {
    username: `e2e-${id}`,
    email: `e2e-${id}@example.com`,
    // Random per run; only lives in this test.
    password: `Pw-${randomBytes(12).toString('base64url')}`,
  }
}

const KEYCLOAK_AUTH = /localhost:8180\/realms\/crypto-trading\/protocol\/openid-connect\/auth/

async function registerInKeycloak(page: Page, user: ReturnType<typeof newUser>) {
  await page.locator('a[href*="login-actions/registration"]').click()
  await page.locator('#username').fill(user.username)
  await page.locator('#password').fill(user.password)
  await page.locator('#password-confirm').fill(user.password)
  await page.locator('#email').fill(user.email)
  await page.locator('#firstName').fill('E2E')
  await page.locator('#lastName').fill('Tester')
  await page.locator('input[type="submit"], button[type="submit"]').click()
}

test('register, sign in, see the profile, switch language, sign out', async ({ page }) => {
  const user = newUser()

  await test.step('the home page offers sign-in', async () => {
    await page.goto('/')
    await expect(page.getByRole('heading', { level: 1, name: enUS.home.title })).toBeVisible()
  })

  await test.step('register a new user in Keycloak and come back signed in', async () => {
    await page.getByRole('banner').getByRole('button', { name: enUS.auth.signIn }).click()
    await expect(page).toHaveURL(KEYCLOAK_AUTH)
    // The login page is in the UI language.
    expect(new URL(page.url()).searchParams.get('ui_locales')).toBe('en')
    expect(new URL(page.url()).searchParams.get('code_challenge_method')).toBe('S256')

    // The first GET /api/me also opens the account in ledger (P4-T05).
    const me = page.waitForResponse(
      (response) => response.url().endsWith('/api/me') && response.request().method() === 'GET',
    )
    await registerInKeycloak(page, user)

    await expect(page).toHaveURL('/')
    await expect(page.getByTestId('username')).toHaveText(user.username)
    expect(await (await me).json()).toMatchObject({ fundingStatus: 'FUNDED' })
    await expect(page.getByText(enUS.funding.insufficientTitle)).toHaveCount(0)
  })

  await test.step('the home page lists the pairs with live prices', async () => {
    await expect(page.getByRole('heading', { level: 1, name: enUS.market.title })).toBeVisible()
    await expect(page.locator('tbody tr[data-symbol]')).toHaveCount(5)
    await expect(page.locator('tr[data-symbol="BTC/USD"] [data-testid="price"]')).toHaveText(
      /^[\d,]+\.\d{2}$/,
    )
    // The WebSocket through the gateway is open (ticket, origin check, subscription).
    await expect(page.getByTestId('stream-status')).toHaveAttribute('data-status', 'open')
  })

  await test.step('the trade page shows candles, order book and trades of the pair', async () => {
    await page.locator('tr[data-symbol="BTC/USD"]').click()
    await expect(page).toHaveURL('/trade/BTC-USD')
    await expect(page.getByRole('heading', { level: 1, name: 'BTC/USD' })).toBeVisible()
    await expect(page.getByTestId('candle-chart').locator('canvas').first()).toBeVisible()
    await expect(
      page.locator('[data-testid="order-book"] tr[data-side="bid"]').first(),
    ).toBeVisible()
    await expect(
      page.locator('[data-testid="order-book"] tr[data-side="ask"]').first(),
    ).toBeVisible()
    await expect(page.getByTestId('depth-chart').locator('canvas')).toBeVisible()
    await expect(page.getByRole('link', { name: 'Charting by TradingView' })).toBeVisible()

    await page.getByRole('radio', { name: enUS.trade.timeframe['5m'], exact: true }).click()
    await expect(page).toHaveURL('/trade/BTC-USD?tf=5m')
    await expect(
      page.getByRole('radio', { name: enUS.trade.timeframe['5m'], exact: true }),
    ).toHaveAttribute('aria-checked', 'true')
  })

  await test.step('the portfolio shows the opening 1,000 USD; no admin entry', async () => {
    await page.getByRole('navigation').getByRole('link', { name: enUS.nav.portfolio }).click()
    await expect(page).toHaveURL('/portfolio')
    await expect(page.locator('tr[data-asset="USD"] [data-testid="available"]')).toHaveText(
      '1,000.00',
    )
    await expect(page.locator('tr[data-asset="USD"] [data-testid="frozen"]')).toHaveText('0.00')
    // A regular user has no administration entry and cannot open the page.
    await expect(
      page.getByRole('navigation').getByRole('link', { name: enUS.nav.admin }),
    ).toHaveCount(0)
    await page.goto('/admin/platform')
    await expect(page.getByRole('heading', { level: 1 })).toHaveText(enUS.pages.notFound)
  })

  await test.step('the settings page shows the user', async () => {
    await page.getByRole('navigation').getByRole('link', { name: enUS.nav.settings }).click()
    await expect(page).toHaveURL('/settings')
    await expect(page.getByTestId('profile-email')).toHaveText(user.email)
    await expect(page.getByTestId('profile-username')).toHaveText(user.username)
  })

  await test.step('switching the language changes the page and is saved', async () => {
    const saved = page.waitForResponse(
      (response) =>
        response.url().endsWith('/api/me/preferences') && response.request().method() === 'PUT',
    )
    await page.getByRole('radio', { name: enUS.settings.language.zhCN }).click()
    const response = await saved
    expect(response.status()).toBe(200)
    expect(await response.json()).toMatchObject({ language: 'zh-CN' })

    await expect(page.getByRole('heading', { level: 1 })).toHaveText(zhCN.pages.settings)
    await expect(
      page.getByRole('navigation').getByRole('link', { name: zhCN.nav.market }),
    ).toBeVisible()
    await expect(page.locator('html')).toHaveAttribute('lang', 'zh-CN')

    // Survives a reload: the preference comes back from the server.
    await page.reload()
    await expect(page.getByRole('heading', { level: 1 })).toHaveText(zhCN.pages.settings)
    await expect(page.getByTestId('profile-email')).toHaveText(user.email)
  })

  await test.step('sign out; protected pages ask for the login again', async () => {
    await page.getByRole('button', { name: zhCN.auth.accountMenu }).click()
    await page.getByRole('menuitem', { name: zhCN.auth.signOut }).click()

    await expect(page).toHaveURL('/')
    await expect(
      page.getByRole('banner').getByRole('button', { name: zhCN.auth.signIn }),
    ).toBeVisible()

    await page.goto('/settings')
    await expect(page).toHaveURL(KEYCLOAK_AUTH)
    // Signed out at Keycloak too (the login form is shown again), in the chosen language.
    await expect(page.locator('#username')).toBeVisible()
    expect(new URL(page.url()).searchParams.get('ui_locales')).toBe('zh-CN')
  })
})
