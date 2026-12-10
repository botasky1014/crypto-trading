import { defineConfig, devices } from '@playwright/test'

/**
 * End-to-end tests (P1-T07): a real browser against the running stack. Prerequisites:
 * `scripts/dev.sh up core`, then account and gateway (`./gradlew :services:<name>:bootRun`).
 * The Vite dev server is started here unless one is already running on port 5173.
 *
 *   pnpm -C web e2e
 *
 * Not part of `./gradlew build` or ci.yml; the daily workflow .github/workflows/e2e.yml (P8-T11) starts the
 * whole backend with scripts/e2e-stack.sh and runs every test.
 *
 * Against k3d (P9-T06): `E2E_BASE_URL=https://localhost:8443 pnpm -C web e2e` uses the deployed frontend behind
 * Envoy Gateway instead of the Vite dev server (self-signed certificate accepted).
 */
const target = process.env.E2E_BASE_URL

export default defineConfig({
  testDir: './e2e',
  globalSetup: './e2e/global-setup.ts',
  // One user story after another; the stack is shared and local.
  fullyParallel: false,
  workers: 1,
  retries: 0,
  timeout: 60_000,
  expect: { timeout: 10_000 },
  reporter: [['list'], ['html', { open: 'never', outputFolder: 'playwright-report' }]],
  outputDir: 'test-results',
  use: {
    baseURL: target ?? 'http://localhost:5173',
    ignoreHTTPSErrors: target !== undefined,
    // English browser, so the run does not depend on the machine's language.
    locale: 'en-US',
    colorScheme: 'light',
    // Evidence when something fails: screenshot, video and a trace (open with `pnpm exec
    // playwright show-trace <file>`), all under test-results/.
    screenshot: 'only-on-failure',
    video: 'retain-on-failure',
    trace: 'retain-on-failure',
  },
  projects: [{ name: 'chromium', use: { ...devices['Desktop Chrome'] } }],
  webServer: target
    ? undefined
    : {
        command: 'pnpm dev',
        url: 'http://localhost:5173',
        reuseExistingServer: true,
        timeout: 60_000,
      },
})
