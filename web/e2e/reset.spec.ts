import { expect, test } from '@playwright/test'

import enUS from '../src/locales/en-US.json' with { type: 'json' }
import { KEYCLOAK_AUTH, newUser, registerInKeycloak } from './support'

/**
 * Self-service reset (P6-T09, design.md 5.1.2): a new user resets the account from the settings
 * page after a second confirmation, watches it finish, cannot reset again for 24 hours and finds
 * the reset in "My activity" (audit-service, through Kafka). A running strategy is paused by the
 * reset (P7 acceptance; its first buy is sold by the reset). Needs strategy besides the reset's
 * services.
 */
test('a user resets the account from the settings page', async ({ page }) => {
  const user = newUser()

  await test.step('register and come back with the opening USD', async () => {
    await page.goto('/')
    await page.getByRole('banner').getByRole('button', { name: enUS.auth.signIn }).click()
    await expect(page).toHaveURL(KEYCLOAK_AUTH)
    await registerInKeycloak(page, user)
    await expect(page.getByTestId('username')).toHaveText(user.username)
  })

  await test.step('a DCA strategy runs and makes its first buy', async () => {
    await page.goto('/strategies')
    await page.getByTestId('new-strategy').click()
    await page.locator('#strategy-type').selectOption('DCA')
    await page.locator('#strategy-symbol').selectOption('BTC/USD')
    await page.locator('#param-amount').fill('15')
    await page.getByTestId('create-submit').click()
    const row = page.locator('tr[data-strategy-id]')
    await row.getByTestId('start').click()
    await expect(row.getByTestId('strategy-status')).toHaveText(enUS.strategies.status.RUNNING)
    await expect(row.getByTestId('signal-count')).toHaveText('1', { timeout: 30_000 })
  })

  await test.step('the reset asks for a second confirmation; canceling changes nothing', async () => {
    await page.goto('/settings')
    await page.getByTestId('reset-start').click()
    const dialog = page.getByRole('dialog', { name: enUS.settings.reset.confirmTitle })
    await expect(dialog).toBeVisible()
    await expect(dialog).toContainText(enUS.settings.reset.effects.assets)
    await dialog.getByRole('button', { name: enUS.common.cancel }).click()
    await expect(dialog).toHaveCount(0)
    await expect(page.getByTestId('reset-start')).toBeEnabled()
  })

  await test.step('confirm: the reset runs and the user is told when it is done', async () => {
    await page.getByTestId('reset-start').click()
    const started = page.waitForResponse(
      (response) =>
        response.url().endsWith('/api/me/reset') && response.request().method() === 'POST',
    )
    await page.getByTestId('reset-confirm').click()
    expect((await started).status()).toBe(202)
    await expect(page.getByText(enUS.settings.reset.doneTitle)).toBeVisible({ timeout: 30_000 })
  })

  await test.step('the reset paused the strategy', async () => {
    await page.goto('/strategies')
    await expect(page.locator('tr[data-strategy-id]').getByTestId('strategy-status')).toHaveText(
      enUS.strategies.status.PAUSED,
    )
    await page.goto('/settings')
  })

  await test.step('the next reset is only possible 24 hours later', async () => {
    await expect(page.getByTestId('reset-next')).toBeVisible()
    await expect(page.getByTestId('reset-start')).toBeDisabled()
  })

  await test.step('"My activity" lists the reset', async () => {
    const row = page
      .getByTestId('activity-row')
      .filter({ hasText: enUS.audit.actions.ACCOUNT_RESET })
    await expect(async () => {
      await page.reload()
      await expect(row.first()).toBeVisible({ timeout: 2_000 })
    }).toPass({ timeout: 30_000 })
  })
})
