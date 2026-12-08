import { expect, test } from '@playwright/test'

import enUS from '../src/locales/en-US.json' with { type: 'json' }
import { newUser, registerInKeycloak } from './support'

/**
 * Trading in the browser (P5-T09), against alpaca-mock: a new user buys BTC at market and sees
 * the fill and the new balances, places a limit buy below the market and cancels it, and finds
 * both orders in the history. Needs order, risk and ledger besides the smoke test's services.
 */

/** A toast text from the locale with the order id as a wildcard. */
function toast(template: string, side: string): RegExp {
  const text = template
    .replace('{side}', side)
    .replace('{symbol}', 'BTC/USD')
    .replace(/[.*+?^$()|[\]\\]/g, '\\$&')
    .replace('{id}', '\\d+')
  return new RegExp(text)
}

test('buy at market, see the fill and the balances, cancel a limit order', async ({ page }) => {
  const user = newUser()

  await test.step('sign up and open the trade page', async () => {
    await page.goto('/trade/BTC-USD')
    await registerInKeycloak(page, user)
    await expect(page).toHaveURL('/trade/BTC-USD')
    await expect(page.getByTestId('available')).toHaveText('1,000.00 USD')
    await expect(page.getByTestId('open-orders-empty')).toBeVisible()
  })

  await test.step('a market buy fills and the balances follow', async () => {
    await page.locator('[data-type="MARKET"]').click()
    await page.locator('#order-qty').fill('0.001')
    await expect(page.getByTestId('estimated-amount')).toHaveText(/^[\d,]+\.\d{2} USD$/)
    await page.getByTestId('submit-order').click()

    // Pushed through user:orders (order.events -> market-data -> WebSocket).
    await expect(
      page.getByTestId('toast').filter({ hasText: toast(enUS.orders.toast.filled, 'Buy') }),
    ).toBeVisible({ timeout: 20_000 })
    // Pushed through user:balances: less USD available.
    await expect(page.getByTestId('available')).not.toHaveText('1,000.00 USD')

    await page.getByRole('navigation').getByRole('link', { name: enUS.nav.portfolio }).click()
    await expect(page.locator('tr[data-asset="BTC"] [data-testid="available"]')).toHaveText(
      /^0\.000\d+$/,
    )
    await expect(page.locator('tr[data-asset="USD"] [data-testid="frozen"]')).toHaveText('0.00')
  })

  await test.step('a limit buy below the market rests and is canceled', async () => {
    await page.goto('/trade/BTC-USD')
    const price = page.locator('#order-price')
    await expect(price).not.toHaveValue('')
    // 5 % below the last price: rests on the book, within R04's band.
    const below = (Number(await price.inputValue()) * 0.95).toFixed(2)
    await price.fill(below)
    await page.locator('#order-qty').fill('0.001')
    await page.getByTestId('submit-order').click()
    await expect(
      page.getByTestId('toast').filter({ hasText: toast(enUS.orders.toast.submitted, 'Buy') }),
    ).toBeVisible()

    const row = page.getByTestId('open-orders').locator('tr[data-order-id]').first()
    await expect(row.locator('[data-status="ACCEPTED"]')).toBeVisible({ timeout: 20_000 })
    await row.getByTestId('cancel').click()
    await expect(
      page.getByTestId('toast').filter({ hasText: toast(enUS.orders.toast.canceled, 'Buy') }),
    ).toBeVisible({ timeout: 20_000 })
    await expect(page.getByTestId('open-orders-empty')).toBeVisible()
  })

  await test.step('the history has both orders and the fills', async () => {
    await page.getByRole('link', { name: enUS.orders.open.history }).click()
    await expect(page).toHaveURL('/orders')
    const rows = page.getByTestId('order-history').locator('tr[data-order-id]')
    await expect(rows).toHaveCount(2)
    await expect(rows.nth(0).locator('[data-status="CANCELED"]')).toBeVisible()
    await expect(rows.nth(1).locator('[data-status="FILLED"]')).toBeVisible()

    await rows.nth(1).getByTestId('details').click()
    await expect(page.getByTestId('order-detail').getByTestId('fill').first()).toBeVisible()
  })
})
