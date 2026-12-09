/**
 * Fails fast, with instructions, when the backend the tests need is not running (the frontend is
 * started by Playwright's webServer).
 */
const REQUIRED = [
  {
    name: 'Keycloak',
    url: 'http://localhost:8180/realms/crypto-trading/.well-known/openid-configuration',
    start: 'scripts/dev.sh up core',
  },
  {
    name: 'gateway',
    url: 'http://localhost:8080/actuator/health',
    start: './gradlew :services:gateway:bootRun',
  },
  {
    name: 'account (through the gateway)',
    url: 'http://localhost:8080/api-docs/account',
    start: './gradlew :services:account:bootRun',
  },
  {
    name: 'order (through the gateway)',
    url: 'http://localhost:8080/api-docs/order',
    start: './gradlew :services:order:bootRun (with risk and ledger)',
  },
  {
    name: 'ledger (through the gateway)',
    url: 'http://localhost:8080/api-docs/ledger',
    start: './gradlew :services:ledger:bootRun',
  },
  {
    name: 'audit-service (through the gateway)',
    url: 'http://localhost:8080/api-docs/audit-service',
    start: './gradlew :services:audit-service:bootRun',
  },
  {
    name: 'market-data (through the gateway)',
    url: 'http://localhost:8080/api-docs/market-data',
    start: 'scripts/dev.sh up core mq mock && ./gradlew :services:market-data:bootRun',
  },
  {
    name: 'strategy (through the gateway)',
    url: 'http://localhost:8080/api-docs/strategy',
    start: './gradlew :services:strategy:bootRun',
  },
]

export default async function globalSetup() {
  const missing: string[] = []
  for (const service of REQUIRED) {
    const ok = await fetch(service.url)
      .then((response) => response.ok)
      .catch(() => false)
    if (!ok) missing.push(`  - ${service.name}: ${service.url} (start with: ${service.start})`)
  }
  if (missing.length > 0) {
    throw new Error(`E2E prerequisites are not running:\n${missing.join('\n')}`)
  }
}
