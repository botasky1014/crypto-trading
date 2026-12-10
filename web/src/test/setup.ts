import { enableAutoUnmount } from '@vue/test-utils'
import { afterAll, afterEach, beforeAll } from 'vitest'

import { setBaseUrl, setTokenSource } from '@/shared/api/http'

import { API, server } from './server'

// Unhandled requests fail the test instead of silently reaching the network.
beforeAll(() => server.listen({ onUnhandledFrame: 'error' }))
// A component left mounted keeps its timers and queries running into the next test, where its
// requests reach that test's handlers.
enableAutoUnmount(afterEach)
afterEach(() => {
  server.resetHandlers()
  localStorage.clear()
  setTokenSource(null)
  document.documentElement.className = ''
  delete document.documentElement.dataset.priceColor
})
afterAll(() => server.close())

setBaseUrl(API)
