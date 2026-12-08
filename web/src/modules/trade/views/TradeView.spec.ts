import { flushPromises } from '@vue/test-utils'
import { http, HttpResponse, ws } from 'msw'
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest'

import enUS from '@/locales/en-US.json'
import zhCN from '@/locales/zh-CN.json'
import type { Asset, Bar, MarketSnapshot } from '@/modules/market/types'
import { resetMarketStream } from '@/shared/composables/useMarketStream'
import { usePreferencesStore } from '@/shared/stores/preferences'
import { render } from '@/test/render'
import { API, server } from '@/test/server'

import TradeView from './TradeView.vue'

/** What the page did with the charts (canvas libraries do not run in jsdom). */
const charts = vi.hoisted(() => ({
  candles: [] as { setData: unknown[][]; updates: [unknown, boolean | undefined][] }[],
  removed: 0,
  depthOptions: [] as Record<string, unknown>[],
}))

vi.mock('lightweight-charts', () => {
  const series = () => {
    const record = { setData: [] as unknown[][], updates: [] as [unknown, boolean | undefined][] }
    return {
      record,
      api: {
        setData: (data: unknown[]) => record.setData.push(data),
        update: (item: unknown, historical?: boolean) => record.updates.push([item, historical]),
        applyOptions: () => undefined,
      },
    }
  }
  return {
    CandlestickSeries: 'Candlestick',
    HistogramSeries: 'Histogram',
    createChart: () => ({
      addSeries: (type: string) => {
        const created = series()
        if (type === 'Candlestick') charts.candles.push(created.record)
        return created.api
      },
      applyOptions: () => undefined,
      priceScale: () => ({ applyOptions: () => undefined }),
      timeScale: () => ({ scrollToRealTime: () => undefined }),
      remove: () => (charts.removed += 1),
    }),
  }
})

vi.mock('echarts/core', () => ({
  use: () => undefined,
  init: () => ({
    setOption: (option: Record<string, unknown>) => charts.depthOptions.push(option),
    resize: () => undefined,
    dispose: () => undefined,
  }),
}))
vi.mock('echarts/charts', () => ({ LineChart: {} }))
vi.mock('echarts/components', () => ({ GridComponent: {}, TooltipComponent: {} }))
vi.mock('echarts/renderers', () => ({ CanvasRenderer: {} }))

const T0 = Date.UTC(2026, 11, 7, 1, 0)

function asset(symbol: string): Asset {
  return {
    symbol,
    status: 'ACTIVE',
    minOrderSize: '0.000022899',
    qtyIncrement: '0.000000001',
    priceIncrement: '0.000000001',
    minOrderNotional: '10',
    updatedAt: '2026-12-07T00:05:00Z',
  }
}

const SNAPSHOT: MarketSnapshot = {
  symbol: 'BTC/USD',
  price: '97000.5',
  time: '2026-12-07T01:00:00Z',
  open24h: '96000',
  change24h: '1000.5',
  changePercent24h: '1.0422',
  bids: [
    { price: '96990', size: '0.5' },
    { price: '96980', size: '1' },
  ],
  asks: [
    { price: '97010', size: '0.25' },
    { price: '97020', size: '2' },
  ],
}

function history(count: number): Bar[] {
  return Array.from({ length: count }, (_, i) => ({
    time: new Date(T0 + i * 60_000).toISOString(),
    open: '97000',
    high: '97100',
    low: '96900',
    close: '97050',
    volume: '1.5',
    vwap: null,
    tradeCount: null,
  }))
}

function fakeMarketData() {
  const subscribed: string[] = []
  const unsubscribed: string[] = []
  const barRequests: string[] = []
  const clients: { send(data: string): void }[] = []
  server.use(
    http.get(`${API}/api/assets`, () => HttpResponse.json(['BTC/USD', 'ETH/USD'].map(asset))),
    http.get(`${API}/api/market/:symbol/snapshot`, () => HttpResponse.json(SNAPSHOT)),
    http.get(`${API}/api/balances`, () =>
      HttpResponse.json([{ asset: 'USD', available: '1000', frozen: '0' }]),
    ),
    http.get(`${API}/api/orders`, () =>
      HttpResponse.json({ items: [], page: 1, size: 50, total: 0 }),
    ),
    http.get(`${API}/api/market/:symbol/bars`, ({ request }) => {
      barRequests.push(new URL(request.url).searchParams.get('tf') ?? '')
      return HttpResponse.json(history(3))
    }),
    http.post(`${API}/api/ws-ticket`, () => HttpResponse.json({ ticket: 't', expiresIn: 30 })),
    ws.link('ws://api.test/ws').addEventListener('connection', ({ client }) => {
      clients.push(client)
      client.addEventListener('message', (event) => {
        const message = JSON.parse(String(event.data)) as { op: string; channels?: string[] }
        if (message.op === 'subscribe') subscribed.push(...message.channels!)
        if (message.op === 'unsubscribe') unsubscribed.push(...message.channels!)
      })
    }),
  )
  const push = (ch: string, data: unknown) => clients[0]!.send(JSON.stringify({ ch, data }))
  return { subscribed, unsubscribed, barRequests, clients, push }
}

async function renderPage(path = '/trade/BTC-USD') {
  const result = await render(TradeView, { path, signedIn: true })
  await vi.waitFor(async () => {
    await flushPromises()
    expect(result.wrapper.find('[data-testid="order-book"]').exists()).toBe(true)
  })
  return result
}

beforeEach(() => {
  charts.candles.length = 0
  charts.removed = 0
  charts.depthOptions.length = 0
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

afterEach(() => resetMarketStream())

describe('TradeView', () => {
  it('shows the snapshot first: price, change and order book', async () => {
    fakeMarketData()
    const { wrapper } = await renderPage()

    expect(wrapper.get('[data-testid="last-price"]').text()).toBe('97,000.50')
    expect(wrapper.get('[data-testid="last-change"]').text()).toBe('+1.04%')
    expect(wrapper.findAll('tr[data-side="ask"]')).toHaveLength(2)
    expect(wrapper.findAll('tr[data-side="bid"]')).toHaveLength(2)
    expect(wrapper.get('[data-testid="spread"]').text()).toBe('20.00')
    expect(wrapper.get('[data-testid="order-panel"]').text()).toContain(
      enUS.trade.orderForm.submitBuy.replace('{asset}', 'BTC'),
    )
    await vi.waitFor(async () => {
      await flushPromises()
      expect(wrapper.find('[data-testid="open-orders-empty"]').exists()).toBe(true)
    })
  })

  it('subscribes the live channels of the pair', async () => {
    const market = fakeMarketData()
    await renderPage()

    await vi.waitFor(() =>
      expect(market.subscribed).toEqual(
        expect.arrayContaining([
          'ticker:BTC/USD',
          'book:BTC/USD',
          'bars:BTC/USD:1m',
          'trades:BTC/USD',
        ]),
      ),
    )
  })

  it('draws the history, then continues it with pushed bars and ticks', async () => {
    const market = fakeMarketData()
    await renderPage()
    await vi.waitFor(() => expect(charts.candles[0]?.setData.at(-1)).toHaveLength(3))
    await vi.waitFor(() => expect(market.subscribed).toContain('bars:BTC/USD:1m'))
    const chart = charts.candles[0]!

    // The last history bar again (it changed), then a tick in the next minute.
    market.push('bars:BTC/USD:1m', {
      t: T0 + 120_000,
      o: '97000',
      h: '97300',
      l: '96900',
      c: '97200',
      v: '2',
    })
    await vi.waitFor(() => expect(chart.updates).toHaveLength(1))
    market.push('ticker:BTC/USD', { p: '97250', chg24h: '1.3', ts: T0 + 185_000 })
    await vi.waitFor(() => expect(chart.updates).toHaveLength(2))

    expect(chart.updates[0]).toEqual([
      { time: (T0 + 120_000) / 1000, open: 97000, high: 97300, low: 96900, close: 97200 },
      false,
    ])
    expect(chart.updates[1]).toEqual([
      { time: (T0 + 180_000) / 1000, open: 97250, high: 97250, low: 97250, close: 97250 },
      false,
    ])
    // No gap: the history ends at T0 + 2 min, the live candle is the next minute.
    expect(chart.setData).toHaveLength(1)
  })

  it('switches the timeframe: new history, new bar channel', async () => {
    const market = fakeMarketData()
    const { wrapper, router } = await renderPage()
    await vi.waitFor(() => expect(market.subscribed).toContain('bars:BTC/USD:1m'))
    // The page loads more than the chart (balances, open orders): wait until the 1m history went out.
    await vi.waitFor(async () => {
      await flushPromises()
      expect(market.barRequests).toEqual(['1m'])
    })

    await wrapper.get('[data-timeframe="5m"]').trigger('click')
    await vi.waitFor(async () => {
      await flushPromises()
      expect(market.subscribed).toContain('bars:BTC/USD:5m')
    })

    expect(router.currentRoute.value.query.tf).toBe('5m')
    await vi.waitFor(() => expect(market.barRequests).toEqual(['1m', '5m']))
    await vi.waitFor(() => expect(market.unsubscribed).toContain('bars:BTC/USD:1m'))
    expect(charts.removed).toBe(1)

    // Daily candles are built from the minute bars.
    await wrapper.get('[data-timeframe="1d"]').trigger('click')
    await vi.waitFor(async () => {
      await flushPromises()
      expect(market.barRequests).toEqual(['1m', '5m', '1d'])
    })
    await vi.waitFor(() =>
      expect(market.subscribed.filter((c) => c === 'bars:BTC/USD:1m')).toHaveLength(2),
    )
  })

  it('keeps the order book table and the depth chart on the same numbers', async () => {
    const market = fakeMarketData()
    const { wrapper } = await renderPage()
    await vi.waitFor(() => expect(market.subscribed).toContain('book:BTC/USD'))

    market.push('book:BTC/USD', {
      bids: [
        ['96995', '0.3'],
        ['96990', '0.2'],
      ],
      asks: [
        ['97005', '0.1'],
        ['97006', '0.4'],
        ['97007', '1'],
      ],
      ts: T0,
    })
    await vi.waitFor(async () => {
      await flushPromises()
      expect(wrapper.findAll('tr[data-side="ask"]')).toHaveLength(3)
    })

    const totals = (side: string) =>
      wrapper
        .findAll(`tr[data-side="${side}"] [data-testid="total"]`)
        .map((cell) => Number(cell.text().replace(/,/g, '')))
    const series = charts.depthOptions.at(-1)!.series as { data: [number, number][] }[]
    // Table: asks from the worst down to the best; chart: from the best outwards.
    expect(totals('ask').reverse()).toEqual(series[1]!.data.map(([, total]) => total))
    expect(totals('bid')).toEqual(series[0]!.data.map(([, total]) => total).reverse())
    expect(series[1]!.data).toEqual([
      [97005, 0.1],
      [97006, 0.5],
      [97007, 1.5],
    ])
  })

  it('lists the latest trades newest first, colored by side', async () => {
    const market = fakeMarketData()
    const { wrapper } = await renderPage()
    expect(wrapper.get('[data-testid="recent-trades"]').text()).toContain(enUS.trade.trades.empty)
    await vi.waitFor(() => expect(market.subscribed).toContain('trades:BTC/USD'))

    market.push('trades:BTC/USD', [
      { p: '97001', s: '0.01', side: 'BUY', ts: T0 },
      { p: '97000', s: '0.02', side: 'SELL', ts: T0 + 1000 },
    ])
    market.push('trades:BTC/USD', [{ p: '97002', s: '0.5', side: null, ts: T0 + 2000 }])
    await vi.waitFor(async () => {
      await flushPromises()
      expect(wrapper.findAll('[data-testid="trade"]')).toHaveLength(3)
    })

    const rows = wrapper.findAll('[data-testid="trade"]')
    expect(rows.map((row) => row.find('td').text())).toEqual([
      '97,002.00',
      '97,000.00',
      '97,001.00',
    ])
    expect(rows.map((row) => row.find('td').attributes('data-side'))).toEqual([
      'NONE',
      'SELL',
      'BUY',
    ])
    expect(rows[1]!.find('td').classes()).toContain('text-down')
    expect(rows[2]!.find('td').classes()).toContain('text-up')
  })

  it('says so for an unknown pair and subscribes nothing', async () => {
    const market = fakeMarketData()
    const { wrapper } = await render(TradeView, { path: '/trade/XYZ-USD', signedIn: true })
    await vi.waitFor(async () => {
      await flushPromises()
      expect(wrapper.find('[data-testid="unknown-pair"]').exists()).toBe(true)
    })

    expect(wrapper.get('[data-testid="unknown-pair"]').text()).toContain('XYZ/USD')
    expect(market.subscribed).toEqual([])
  })

  it('is translated', async () => {
    fakeMarketData()
    const { wrapper, i18n } = await renderPage()
    usePreferencesStore()
    i18n.global.locale.value = 'zh-CN'
    await flushPromises()

    expect(wrapper.text()).toContain(zhCN.trade.book.title)
    expect(wrapper.text()).toContain(zhCN.trade.trades.title)
    expect(wrapper.text()).toContain(zhCN.trade.timeframe['1d'])
    expect(wrapper.text()).toContain(zhCN.trade.orderPanel.title)
    expect(wrapper.text()).toContain(zhCN.orders.open.title)
  })
})
