import { flushPromises } from '@vue/test-utils'
import { http, HttpResponse, ws } from 'msw'
import { afterEach, describe, expect, it, vi } from 'vitest'

import enUS from '@/locales/en-US.json'
import zhCN from '@/locales/zh-CN.json'
import type { Asset } from '@/modules/market/types'
import { resetMarketStream } from '@/shared/composables/useMarketStream'
import { render } from '@/test/render'
import { API, server } from '@/test/server'

import type { Balance } from '../api/portfolio'
import PortfolioView from './PortfolioView.vue'

const BTC: Asset = {
  symbol: 'BTC/USD',
  status: 'ACTIVE',
  minOrderSize: '0.0001',
  qtyIncrement: '0.000001',
  priceIncrement: '0.01',
  minOrderNotional: '10',
  updatedAt: '2026-12-07T00:05:00Z',
}

/** ledger and market-data as the gateway serves them, with a WebSocket that can push. */
function fakeServer(balances: Balance[]) {
  const sent: unknown[] = []
  const clients: { send(data: string): void }[] = []
  server.use(
    http.get(`${API}/api/balances`, () => HttpResponse.json(balances)),
    http.get(`${API}/api/assets`, () => HttpResponse.json([BTC])),
    http.post(`${API}/api/ws-ticket`, () => HttpResponse.json({ ticket: 't', expiresIn: 30 })),
    ws.link('ws://api.test/ws').addEventListener('connection', ({ client }) => {
      clients.push(client)
      client.addEventListener('message', (event) => sent.push(JSON.parse(String(event.data))))
    }),
  )
  const push = (data: unknown) => clients[0]!.send(JSON.stringify({ ch: 'user:balances', data }))
  return { sent, clients, push }
}

async function renderPage(locale: 'en-US' | 'zh-CN' = 'en-US') {
  const result = await render(PortfolioView, { path: '/portfolio', signedIn: true, locale })
  await vi.waitFor(async () => {
    await flushPromises()
    expect(result.wrapper.find('[data-asset], [data-testid="balances-empty"]').exists()).toBe(true)
  })
  return result
}

function cell(wrapper: Awaited<ReturnType<typeof render>>['wrapper'], asset: string, id: string) {
  return wrapper.get(`tr[data-asset="${asset}"] [data-testid="${id}"]`).text()
}

afterEach(() => resetMarketStream())

describe('PortfolioView', () => {
  it('lists the balances, USD first, truncated to each asset precision', async () => {
    fakeServer([
      { asset: 'BTC', available: '0.123456789000000000', frozen: '0.000000000000000000' },
      { asset: 'USD', available: '1000.009000000000000000', frozen: '0.000000000000000000' },
    ])
    const { wrapper } = await renderPage()

    expect(wrapper.findAll('tr[data-asset]').map((row) => row.attributes('data-asset'))).toEqual([
      'USD',
      'BTC',
    ])
    expect(cell(wrapper, 'USD', 'available')).toBe('1,000.00')
    expect(cell(wrapper, 'BTC', 'available')).toBe('0.123456')
    expect(wrapper.text()).toContain(enUS.portfolio.balances.frozen)
  })

  it('applies user:balances pushes without subscribing to them', async () => {
    const fake = fakeServer([
      { asset: 'USD', available: '1000.000000000000000000', frozen: '0.000000000000000000' },
    ])
    const { wrapper } = await renderPage()
    await vi.waitFor(() => expect(fake.clients).toHaveLength(1))

    fake.push({ asset: 'USD', available: '900', frozen: '100', ts: 1 })
    fake.push({ asset: 'BTC', available: '0.5', frozen: '0', ts: 2 })

    await vi.waitFor(async () => {
      await flushPromises()
      expect(cell(wrapper, 'USD', 'available')).toBe('900.00')
    })
    expect(cell(wrapper, 'USD', 'frozen')).toBe('100.00')
    expect(cell(wrapper, 'BTC', 'available')).toBe('0.500000')
    expect(JSON.stringify(fake.sent)).not.toContain('user:')
  })

  it('says so when there are no funds, in Chinese too', async () => {
    fakeServer([])
    const { wrapper } = await renderPage('zh-CN')

    expect(wrapper.get('[data-testid="balances-empty"]').text()).toBe(zhCN.portfolio.balances.empty)
  })
})
