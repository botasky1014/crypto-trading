import { expect, test } from '@playwright/test'

import enUS from '../src/locales/en-US.json' with { type: 'json' }
import { FIRST_TRADE_TIMEOUT, newUser, registerInKeycloak } from './support'

/**
 * Strategies in the browser (P7-T10), against alpaca-mock: a new user creates a DCA strategy,
 * starts it and sees its first buy (DCA buys when started) as a signal with a filled order. Needs
 * strategy besides the trading test's services; deleting it afterwards keeps the user's running
 * count low.
 */
test('create a DCA strategy and see its first order', async ({ page }) => {
  const user = newUser()

  await test.step('sign up and open the strategies page', async () => {
    await page.goto('/strategies')
    await registerInKeycloak(page, user)
    await expect(page).toHaveURL('/strategies')
    await expect(page.getByTestId('strategies-empty')).toBeVisible()
  })

  await test.step('create a DCA strategy: it starts paused', async () => {
    await page.getByTestId('new-strategy').click()
    await page.locator('#strategy-type').selectOption('DCA')
    await page.locator('#strategy-symbol').selectOption('BTC/USD')
    await page.locator('#param-interval').selectOption('1d')
    await page.locator('#param-amount').fill('15')
    await page.getByTestId('create-submit').click()
    await expect(
      page.getByTestId('toast').filter({ hasText: enUS.strategies.form.created }),
    ).toBeVisible()

    const row = page.locator('tr[data-strategy-id]')
    await expect(row).toHaveCount(1)
    await expect(row.getByTestId('strategy-status')).toHaveText(enUS.strategies.status.PAUSED)
    await expect(row.getByTestId('strategy-params')).toContainText(enUS.strategies.options['1d'])
  })

  await test.step('start it and see the first buy filled', async () => {
    const row = page.locator('tr[data-strategy-id]')
    await row.getByTestId('start').click()
    await expect(row.getByTestId('strategy-status')).toHaveText(enUS.strategies.status.RUNNING)
    // Signal -> strategy.signals -> executor -> order -> alpaca-mock -> order.events.
    await expect(row.getByTestId('signal-count')).toHaveText('1', { timeout: 30_000 })

    await row.getByTestId('show-signals').click()
    const signal = page.getByTestId('signals').locator('tr[data-signal-id]')
    await expect(signal).toHaveCount(1)
    await expect(signal.getByTestId('signal-status')).toHaveText(enUS.orders.status.FILLED, {
      timeout: 30_000,
    })
    await signal.getByTestId('signal-order').click()
    await expect(page.getByTestId('order-detail').getByTestId('fill').first()).toBeVisible()
    await page.keyboard.press('Escape')
  })

  await test.step('pause and delete it', async () => {
    const row = page.locator('tr[data-strategy-id]')
    await row.getByTestId('pause').click()
    await expect(row.getByTestId('strategy-status')).toHaveText(enUS.strategies.status.PAUSED)
    await row.getByTestId('delete').click()
    await page.getByTestId('delete-confirm').click()
    await expect(page.getByTestId('strategies-empty')).toBeVisible()
  })
})

/**
 * The other two types from the form (P7-T10 checklist: every type can be created and run). The
 * grid's range lies within risk's price band (R04, 10 %) around the mock's BTC price (about
 * 45,000): its levels 42,000 and 44,000 get limit buys, resting unless the price falls that far;
 * the pause cancels the resting ones.
 */
test('create and run a moving average and a grid strategy', async ({ page }) => {
  // The grid lays out its levels at the first trade price (see FIRST_TRADE_TIMEOUT).
  test.setTimeout(test.info().timeout + FIRST_TRADE_TIMEOUT)
  const user = newUser()
  await page.goto('/strategies')
  await registerInKeycloak(page, user)
  await expect(page.getByTestId('strategies-empty')).toBeVisible()

  async function create(type: string, params: Record<string, string>) {
    await page.getByTestId('new-strategy').click()
    await page.locator('#strategy-type').selectOption(type)
    await page.locator('#strategy-symbol').selectOption('BTC/USD')
    for (const [name, value] of Object.entries(params)) {
      const input = page.locator(`#param-${name}`)
      if ((await input.evaluate((element) => element.tagName)) === 'SELECT') {
        await input.selectOption(value)
      } else {
        await input.fill(value)
      }
    }
    await page.getByTestId('create-submit').click()
    await expect(page.getByRole('dialog')).toBeHidden()
  }

  await create('MA_CROSS', { timeframe: '1m', fastPeriod: '2', slowPeriod: '3', amount: '15' })
  await create('GRID', {
    lowerPrice: '42000',
    upperPrice: '48000',
    gridCount: '3',
    qtyPerGrid: '0.001',
  })
  const rows = page.locator('tr[data-strategy-id]')
  await expect(rows).toHaveCount(2)
  await expect(rows.nth(1).getByTestId('strategy-params')).toContainText('Quantity per grid (BTC)')

  for (const index of [0, 1]) {
    await rows.nth(index).getByTestId('start').click()
    await expect(rows.nth(index).getByTestId('strategy-status')).toHaveText(
      enUS.strategies.status.RUNNING,
    )
  }

  const grid = rows.nth(1)
  await expect(grid.getByTestId('signal-count')).toHaveText('2', {
    timeout: 30_000 + FIRST_TRADE_TIMEOUT,
  })
  await grid.getByTestId('show-signals').click()
  const signals = page.getByTestId('signals').locator('tr[data-signal-id]')
  await expect(signals).toHaveCount(2)
  const { ACCEPTED, FILLED, CANCELED } = enUS.orders.status
  for (const index of [0, 1]) {
    await expect(signals.nth(index).getByTestId('signal-status')).toHaveText(
      new RegExp(`^(${ACCEPTED}|${FILLED})$`),
      { timeout: 30_000 },
    )
  }

  // Paused: its resting orders are canceled (strategy's job, every 15 seconds).
  await grid.getByTestId('pause').click()
  for (const index of [0, 1]) {
    await expect(signals.nth(index).getByTestId('signal-status')).toHaveText(
      new RegExp(`^(${CANCELED}|${FILLED})$`),
      { timeout: 60_000 },
    )
  }

  await rows.nth(0).getByTestId('pause').click()
  for (let left = 2; left > 0; left--) {
    await rows.first().getByTestId('delete').click()
    await page.getByTestId('delete-confirm').click()
    await expect(rows).toHaveCount(left - 1)
  }
})
