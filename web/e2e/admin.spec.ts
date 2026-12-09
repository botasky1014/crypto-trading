import { expect, test } from '@playwright/test'
import { randomBytes } from 'node:crypto'

import enUS from '../src/locales/en-US.json' with { type: 'json' }
import { devAdmin, KEYCLOAK_AUTH, signInToKeycloak } from './support'

/** The config the test edits; it only replaces its own comment line, so no rule changes. */
const DATA_ID = 'risk.yaml'
const MARK = '# e2e-run:'

/**
 * Administration (P6-T09): the dev admin changes a business config (diff preview, reason) and
 * finds the change on the audit page with its before / after.
 */
test('an admin changes a config and finds it in the audit log', async ({ page }) => {
  const run = `${MARK} ${Date.now().toString(36)}${randomBytes(3).toString('hex')}`

  await test.step('sign in as the dev admin', async () => {
    await page.goto('/')
    await page.getByRole('banner').getByRole('button', { name: enUS.auth.signIn }).click()
    await expect(page).toHaveURL(KEYCLOAK_AUTH)
    await signInToKeycloak(page, devAdmin())
    await expect(page.getByTestId('username')).toHaveText('admin')
  })

  await test.step('edit the config: the changes are previewed, a reason is required', async () => {
    await page.goto('/admin/configs')
    await expect(
      page.getByRole('heading', { level: 1, name: enUS.pages.adminConfigs }),
    ).toBeVisible()
    await page.locator(`[data-data-id="${DATA_ID}"]`).click()
    const editor = page.getByTestId('config-content')
    await expect(editor).toBeVisible()
    const kept = (await editor.inputValue())
      .split('\n')
      .filter((line) => !line.startsWith(MARK))
      .join('\n')
      .replace(/\n*$/, '\n')
    await editor.fill(`${kept}${run}\n`)
    await expect(page.locator('[data-kind="added"]', { hasText: run })).toBeVisible()

    await page.getByTestId('config-save').click()
    await expect(page.getByText(enUS.admin.reasonRequired)).toBeVisible()

    await page.getByTestId('config-reason').fill('e2e: audit trail check')
    const saved = page.waitForResponse(
      (response) =>
        response.url().endsWith(`/api/admin/configs/${DATA_ID}`) &&
        response.request().method() === 'PUT',
    )
    await page.getByTestId('config-save').click()
    expect((await saved).status()).toBe(200)
    await expect(page.getByTestId('diff-unchanged')).toBeVisible()
  })

  await test.step('the audit page shows the change with its before / after', async () => {
    await page.getByRole('link', { name: enUS.pages.adminAudit }).click()
    await expect(page).toHaveURL('/admin/audit')
    await page.locator('#audit-action').fill('CONFIG_UPDATE')
    await page.locator('#audit-resource-id').fill(DATA_ID)
    const added = page.getByRole('dialog').locator('[data-kind="added"]', { hasText: run })
    // audit-service consumes the record from Kafka; search again until it is there.
    await expect(async () => {
      await page.keyboard.press('Escape')
      await page.getByTestId('audit-search').click()
      await page.getByTestId('audit-row').first().click()
      await expect(added).toBeVisible({ timeout: 2_000 })
    }).toPass({ timeout: 30_000 })
    await expect(page.getByRole('dialog').locator('[data-field="reason"]')).toHaveText(
      'e2e: audit trail check',
    )
  })
})
