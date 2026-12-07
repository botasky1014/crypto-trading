import { flushPromises } from '@vue/test-utils'
import { http, HttpResponse, ws } from 'msw'
import { afterEach, describe, expect, it, vi } from 'vitest'
import { defineComponent, h } from 'vue'

import { type FundingStatus, useMeQuery } from '@/shared/api/me'
import { render } from '@/test/render'
import { API, sampleMe, server } from '@/test/server'

import { useFundingRefresh } from './useFundingRefresh'
import { resetMarketStream } from './useMarketStream'

/** The funding status as App.vue shows it, refreshed by the composable. */
const Status = defineComponent({
  setup() {
    const me = useMeQuery()
    useFundingRefresh(() => me.data.value?.fundingStatus, { interval: 10, attempts: 5 })
    return () => h('p', { 'data-testid': 'status' }, me.data.value?.fundingStatus ?? '')
  },
})

/** account answers INSUFFICIENT_PLATFORM_FUNDS `shortFor` times, FUNDED afterwards. */
function fakeServer(shortFor: number) {
  let meCalls = 0
  const clients: { send(data: string): void }[] = []
  const sent: unknown[] = []
  server.use(
    http.get(`${API}/api/me`, () => {
      meCalls += 1
      const status: FundingStatus = meCalls <= shortFor ? 'INSUFFICIENT_PLATFORM_FUNDS' : 'FUNDED'
      return HttpResponse.json({ ...sampleMe(), fundingStatus: status })
    }),
    http.post(`${API}/api/ws-ticket`, () => HttpResponse.json({ ticket: 't', expiresIn: 30 })),
    ws.link('ws://api.test/ws').addEventListener('connection', ({ client }) => {
      clients.push(client)
      client.addEventListener('message', (event) => sent.push(JSON.parse(String(event.data))))
    }),
  )
  return {
    clients,
    sent,
    meCalls: () => meCalls,
    push: (data: unknown) => clients[0]!.send(JSON.stringify({ ch: 'user:balances', data })),
  }
}

async function renderStatus() {
  const result = await render(Status, { signedIn: true })
  await vi.waitFor(async () => {
    await flushPromises()
    expect(result.wrapper.text()).not.toBe('')
  })
  return result
}

afterEach(() => resetMarketStream())

describe('useFundingRefresh', () => {
  it('refetches the status after a USD top-up until account has updated it', async () => {
    // The first refetch still sees the old status (account has not consumed the event yet).
    const fake = fakeServer(2)
    const { wrapper } = await renderStatus()
    expect(wrapper.text()).toBe('INSUFFICIENT_PLATFORM_FUNDS')
    await vi.waitFor(() => expect(fake.clients).toHaveLength(1))

    fake.push({ asset: 'USD', available: '1000', frozen: '0', ts: 1 })

    await vi.waitFor(async () => {
      await flushPromises()
      expect(wrapper.text()).toBe('FUNDED')
    })
    expect(fake.meCalls()).toBe(3)
    expect(JSON.stringify(fake.sent)).not.toContain('user:')
  })

  it('does not listen to balances once the account is funded', async () => {
    const fake = fakeServer(0)
    const { wrapper } = await renderStatus()
    await new Promise((resolve) => setTimeout(resolve, 30))

    expect(wrapper.text()).toBe('FUNDED')
    expect(fake.clients).toHaveLength(0)
  })

  it('ignores other assets and an empty USD balance', async () => {
    const fake = fakeServer(10)
    await renderStatus()
    await vi.waitFor(() => expect(fake.clients).toHaveLength(1))

    fake.push({ asset: 'BTC', available: '1', frozen: '0', ts: 1 })
    fake.push({ asset: 'USD', available: '0', frozen: '0', ts: 2 })
    await new Promise((resolve) => setTimeout(resolve, 50))

    expect(fake.meCalls()).toBe(1)
  })
})
