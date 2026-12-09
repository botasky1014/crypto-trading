import { flushPromises } from '@vue/test-utils'
import { http, HttpResponse, ws } from 'msw'
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest'

import enUS from '@/locales/en-US.json'
import zhCN from '@/locales/zh-CN.json'
import type { Asset } from '@/modules/market/types'
import { resetMarketStream } from '@/shared/composables/useMarketStream'
import { render } from '@/test/render'
import { API, server } from '@/test/server'

import type { Balance, EquityCurve, Portfolio } from '../api/portfolio'
import PortfolioView from './PortfolioView.vue'

const charts = vi.hoisted(() => ({
  equity: [] as unknown[][],
  equityUpdates: [] as unknown[],
  allocation: [] as Record<string, unknown>[],
}))

vi.mock('lightweight-charts', () => ({
  AreaSeries: {},
  createChart: () => ({
    addSeries: () => ({
      setData: (data: unknown[]) => charts.equity.push(data),
      update: (item: unknown) => charts.equityUpdates.push(item),
      applyOptions: () => undefined,
    }),
    applyOptions: () => undefined,
    timeScale: () => ({ fitContent: () => undefined }),
    remove: () => undefined,
  }),
}))
vi.mock('echarts/core', () => ({
  use: () => undefined,
  init: () => ({
    setOption: (option: Record<string, unknown>) => charts.allocation.push(option),
    resize: () => undefined,
    dispose: () => undefined,
  }),
}))
vi.mock('echarts/charts', () => ({ PieChart: {} }))
vi.mock('echarts/components', () => ({ TooltipComponent: {} }))
vi.mock('echarts/renderers', () => ({ CanvasRenderer: {} }))

/** 0.01 BTC bought for 500 USD, now at 60,000; 500 USD left. */
const PORTFOLIO: Portfolio = {
  equity: '1100.000000000000000000',
  realizedPnlToday: '-2.500000000000000000',
  realizedPnlTotal: '4.000000000000000000',
  unrealizedPnl: '100.000000000000000000',
  asOf: '2026-12-09T10:30:00Z',
  positions: [
    {
      asset: 'BTC',
      qty: '0.010000000000000000',
      avgCost: '50000.000000000000000000',
      cost: '500.000000000000000000',
      price: '60000.000000000000000000',
      value: '600.000000000000000000',
      share: '0.5455',
      unrealizedPnl: '100.000000000000000000',
      unrealizedPnlPercent: '20.00',
    },
    {
      asset: 'USD',
      qty: '500.000000000000000000',
      avgCost: '1',
      cost: '500.000000000000000000',
      price: '1',
      value: '500.000000000000000000',
      share: '0.4545',
      unrealizedPnl: null,
      unrealizedPnlPercent: null,
    },
  ],
}

function curve(range: string): EquityCurve {
  return {
    range,
    points: [
      { time: '2026-12-09T09:00:00Z', equity: '1050' },
      { time: '2026-12-09T10:00:00Z', equity: '1080' },
    ],
    current: { time: '2026-12-09T10:30:00Z', equity: '1100' },
  }
}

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
function fakeServer(balances: Balance[], portfolio: Portfolio = PORTFOLIO) {
  const sent: unknown[] = []
  const clients: { send(data: string): void }[] = []
  const requests = { portfolio: 0, ranges: [] as string[] }
  let current = portfolio
  server.use(
    http.get(`${API}/api/balances`, () => HttpResponse.json(balances)),
    http.get(`${API}/api/portfolio`, () => {
      requests.portfolio += 1
      return HttpResponse.json(current)
    }),
    http.get(`${API}/api/portfolio/equity`, ({ request }) => {
      const range = new URL(request.url).searchParams.get('range')!
      requests.ranges.push(range)
      return HttpResponse.json(curve(range))
    }),
    http.get(`${API}/api/assets`, () => HttpResponse.json([BTC])),
    http.post(`${API}/api/ws-ticket`, () => HttpResponse.json({ ticket: 't', expiresIn: 30 })),
    ws.link('ws://api.test/ws').addEventListener('connection', ({ client }) => {
      clients.push(client)
      client.addEventListener('message', (event) => sent.push(JSON.parse(String(event.data))))
    }),
  )
  const push = (data: unknown) => clients[0]!.send(JSON.stringify({ ch: 'user:balances', data }))
  const tick = (symbol: string, p: string) =>
    clients[0]!.send(JSON.stringify({ ch: `ticker:${symbol}`, data: { p, chg24h: null, ts: 1 } }))
  const serve = (next: Portfolio) => (current = next)
  return { sent, clients, push, tick, serve, requests }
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

beforeEach(() => {
  vi.stubGlobal(
    'ResizeObserver',
    class {
      observe() {}
      disconnect() {}
    },
  )
  // jsdom has no canvas: colors fall back to the token values.
  vi.spyOn(HTMLCanvasElement.prototype, 'getContext').mockReturnValue(null)
})

afterEach(() => {
  resetMarketStream()
  charts.equity.length = 0
  charts.equityUpdates.length = 0
  charts.allocation.length = 0
})

function holding(
  wrapper: Awaited<ReturnType<typeof render>>['wrapper'],
  asset: string,
  id: string,
) {
  return wrapper.get(`tr[data-holding="${asset}"] [data-testid="${id}"]`)
}

async function renderHoldings(locale: 'en-US' | 'zh-CN' = 'en-US') {
  const result = await renderPage(locale)
  await vi.waitFor(async () => {
    await flushPromises()
    expect(result.wrapper.find('[data-holding], [data-testid="holdings-empty"]').exists()).toBe(
      true,
    )
  })
  return result
}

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

  it('shows the totals, the holdings and the allocation of the read model', async () => {
    fakeServer([])
    const { wrapper } = await renderHoldings()

    expect(wrapper.get('[data-testid="total-equity"]').text()).toContain('1,100.00')
    const unrealized = wrapper.get('[data-testid="total-unrealizedPnl"]')
    expect(unrealized.text()).toContain('+100.00')
    expect(unrealized.classes()).toContain('text-up')
    expect(wrapper.get('[data-testid="total-realizedPnlToday"]').classes()).toContain('text-down')
    expect(wrapper.get('[data-testid="total-realizedPnlTotal"]').text()).toContain('+4.00')

    expect(holding(wrapper, 'BTC', 'qty').text()).toBe('0.010000')
    expect(holding(wrapper, 'BTC', 'avg-cost').text()).toBe('50,000.00')
    expect(holding(wrapper, 'BTC', 'price').text()).toBe('60,000.00')
    expect(holding(wrapper, 'BTC', 'value').text()).toBe('600.00')
    expect(holding(wrapper, 'BTC', 'pnl').text()).toMatch(/^\+100\.00\s+\+20\.00%$/)
    expect(holding(wrapper, 'BTC', 'pnl').find('.text-up').exists()).toBe(true)
    expect(holding(wrapper, 'USD', 'pnl').text()).toBe('-')

    const legend = wrapper.findAll('[data-slice]')
    expect(legend.map((item) => item.attributes('data-slice'))).toEqual(['BTC', 'USD'])
    expect(legend[0]!.get('[data-testid="share"]').text()).toBe('54.55%')
    expect(enUS.portfolio.equity.title).toBeTruthy()
    expect(wrapper.text()).toContain(enUS.portfolio.equity.title)
  })

  it('draws the 7-day curve ending at the current equity and switches the range', async () => {
    const fake = fakeServer([])
    const { wrapper } = await renderHoldings()

    await vi.waitFor(() => expect(charts.equity.length).toBeGreaterThan(0))
    expect(fake.requests.ranges).toEqual(['7d'])
    expect(charts.equity.at(-1)).toEqual([
      { time: Date.parse('2026-12-09T09:00:00Z') / 1000, value: 1050 },
      { time: Date.parse('2026-12-09T10:00:00Z') / 1000, value: 1080 },
      { time: Date.parse('2026-12-09T10:30:00Z') / 1000, value: 1100 },
    ])

    await wrapper.get('[data-range="30d"]').trigger('click')
    await vi.waitFor(() => expect(fake.requests.ranges).toEqual(['7d', '30d']))
    expect(wrapper.get('[data-range="30d"]').attributes('aria-checked')).toBe('true')
  })

  it('revalues the holdings and the curve with the live ticker price', async () => {
    const fake = fakeServer([])
    const { wrapper } = await renderHoldings()
    await vi.waitFor(() => expect(fake.clients).toHaveLength(1))
    await vi.waitFor(() => expect(JSON.stringify(fake.sent)).toContain('ticker:BTC/USD'))

    fake.tick('BTC/USD', '40000')

    await vi.waitFor(async () => {
      await flushPromises()
      expect(holding(wrapper, 'BTC', 'price').text()).toBe('40,000.00')
    })
    expect(holding(wrapper, 'BTC', 'value').text()).toBe('400.00')
    expect(holding(wrapper, 'BTC', 'pnl').text()).toMatch(/^-100\.00\s+-20\.00%$/)
    expect(holding(wrapper, 'BTC', 'pnl').find('.text-down').exists()).toBe(true)
    expect(wrapper.get('[data-testid="total-equity"]').text()).toContain('900.00')
    expect(charts.equityUpdates.at(-1)).toEqual({
      time: Date.parse('2026-12-09T10:30:00Z') / 1000,
      value: 900,
    })
  })

  it('fetches the holdings again shortly after a balance push', async () => {
    const fake = fakeServer([])
    const { wrapper } = await renderHoldings()
    await vi.waitFor(() => expect(fake.clients).toHaveLength(1))
    const before = fake.requests.portfolio

    fake.serve({
      ...PORTFOLIO,
      positions: [
        { ...PORTFOLIO.positions[0]!, qty: '0.020000000000000000' },
        PORTFOLIO.positions[1]!,
      ],
    })
    fake.push({ asset: 'BTC', available: '0.02', frozen: '0', ts: 3 })
    // The read model gets a moment to apply the change before the refetch.
    await new Promise((resolve) => setTimeout(resolve, 300))
    expect(fake.requests.portfolio).toBe(before)

    await vi.waitFor(
      async () => {
        await flushPromises()
        expect(holding(wrapper, 'BTC', 'qty').text()).toBe('0.020000')
      },
      { timeout: 3000 },
    )
    expect(fake.requests.portfolio).toBeGreaterThan(before)
  })

  it('says there are no holdings yet, in Chinese', async () => {
    fakeServer([], { ...PORTFOLIO, equity: '0', unrealizedPnl: '0', positions: [] })
    const { wrapper } = await renderHoldings('zh-CN')

    expect(wrapper.get('[data-testid="holdings-empty"]').text()).toBe(zhCN.portfolio.holdings.empty)
    expect(wrapper.text()).toContain(zhCN.portfolio.totals.equity)
    expect(wrapper.text()).toContain(zhCN.portfolio.equity.ranges['30d'])
  })
})
