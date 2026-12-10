import { request } from '@playwright/test'

/**
 * Fails fast, with instructions, when the backend the tests need is not running (the frontend is
 * started by Playwright's webServer). With E2E_BASE_URL (k3d, P9-T06) everything is behind that origin:
 * Keycloak under /auth, the API documents through the gateway's routes.
 */
const target = process.env.E2E_BASE_URL
const keycloak = target ? `${target}/auth` : 'http://localhost:8180'
const gateway = target ?? 'http://localhost:8080'

const k3d = 'deploy/k3d/bootstrap-argocd.sh (all Applications healthy)'

const REQUIRED = [
  {
    name: 'Keycloak',
    url: `${keycloak}/realms/crypto-trading/.well-known/openid-configuration`,
    start: target ? k3d : 'scripts/dev.sh up core',
  },
  // The gateway's Actuator is not routed by Envoy Gateway; the documents below go through the gateway.
  ...(target
    ? []
    : [
        {
          name: 'gateway',
          url: `${gateway}/actuator/health`,
          start: './gradlew :services:gateway:bootRun',
        },
      ]),
  {
    name: 'account (through the gateway)',
    url: `${gateway}/api-docs/account`,
    start: target ? k3d : './gradlew :services:account:bootRun',
  },
  {
    name: 'order (through the gateway)',
    url: `${gateway}/api-docs/order`,
    start: target ? k3d : './gradlew :services:order:bootRun (with risk and ledger)',
  },
  {
    name: 'ledger (through the gateway)',
    url: `${gateway}/api-docs/ledger`,
    start: target ? k3d : './gradlew :services:ledger:bootRun',
  },
  {
    name: 'audit-service (through the gateway)',
    url: `${gateway}/api-docs/audit-service`,
    start: target ? k3d : './gradlew :services:audit-service:bootRun',
  },
  {
    name: 'market-data (through the gateway)',
    url: `${gateway}/api-docs/market-data`,
    start: target
      ? k3d
      : 'scripts/dev.sh up core mq mock && ./gradlew :services:market-data:bootRun',
  },
  {
    name: 'strategy (through the gateway)',
    url: `${gateway}/api-docs/strategy`,
    start: target ? k3d : './gradlew :services:strategy:bootRun',
  },
]

export default async function globalSetup() {
  const http = await request.newContext({ ignoreHTTPSErrors: target !== undefined })
  const missing: string[] = []
  for (const service of REQUIRED) {
    const ok = await http
      .get(service.url)
      .then((response) => response.ok())
      .catch(() => false)
    if (!ok) missing.push(`  - ${service.name}: ${service.url} (start with: ${service.start})`)
  }
  await http.dispose()
  if (missing.length > 0) {
    throw new Error(`E2E prerequisites are not running:\n${missing.join('\n')}`)
  }
}
