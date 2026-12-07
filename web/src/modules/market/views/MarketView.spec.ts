import { flushPromises } from '@vue/test-utils'
import { http, HttpResponse, ws } from 'msw'
import { afterEach, describe, expect, it, vi } from 'vitest'

import enUS from '@/locales/en-US.json'
import zhCN from '@/locales/zh-CN.json'
import { resetMarketStream } from '@/shared/composables/useMarketStream'
import { useApplyPreferences } from '@/shared/composables/useApplyPreferences'
import { usePreferencesStore } from '@/shared/stores/preferences'
import { signIn } from '@/test/auth'
import { render } from '@/test/render'
import { API, server } from '@/test/server'

import type { Asset, Bar, MarketSnapshot } from '../types'
import MarketView from './MarketView.vue'

const SYMBOLS = ['BTC/USD', 'ETH/USD', 'SOL/USD', 'LTC/USD', 'DOGE/USD']
const PRICES: Record<string, string> = {
  'BTC/USD': '97123.456',
  'ETH/USD': '3012.5',
  'SOL/USD': '151.25',
  'LTC/USD': '101.1',
  'DOGE/USD': '0.381234',
}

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

function snapshot(symbol: string): MarketSnapshot {
  return {
    symbol,
    price: PRICES[symbol]!,
    time: '2026-12-07T01:00:00Z',
    open24h: PRICES[symbol]!,
    change24h: '0',
    changePercent24h: symbol === 'ETH/USD' ? '-1.5000' : '0.5000',
    bids: [],
    asks: [],
  }
}

function bars(): Bar[] {
  return [1, 2, 3].map((i) => ({
    time: `2026-12-07T0${i}:00:00Z`,
    open: '1',
    high: '2',
    low: '1',
    close: `${i}`,
    volume: '1',
    vwap: null,
    tradeCount: null,
  }))
}

/** market-data behind the gateway: REST and the WebSocket. */
function fakeMarketData() {
  const subscribed: string[][] = []
  const unsubscribed: string[][] = []
  const clients: { send(data: string): void }[] = []
  const requests: string[] = []
  server.use(
    http.get(`${API}/api/assets`, () => {
      requests.push('assets')
      return HttpResponse.json(SYMBOLS.map(asset))
    }),
    http.get(`${API}/api/market/:symbol/snapshot`, ({ params }) =>
      HttpResponse.json(snapshot(String(params.symbol).replace('-', '/'))),
    ),
    http.get(`${API}/api/market/:symbol/bars`, () => HttpResponse.json(bars())),
    http.post(`${API}/api/ws-ticket`, () => {
      requests.push('ticket')
      return HttpResponse.json({ ticket: 'ticket-1', expiresIn: 30 })
    }),
    ws.link('ws://api.test/ws').addEventListener('connection', ({ client }) => {
      clients.push(client)
      client.addEventListener('message', (event) => {
        const message = JSON.parse(String(event.data)) as { op: string; channels?: string[] }
        if (message.op === 'subscribe') subscribed.push(message.channels!)
        if (message.op === 'unsubscribe') unsubscribed.push(message.channels!)
      })
    }),
  )
  return { subscribed, unsubscribed, clients, requests }
}

/** The page with the preferences applied to the document, as in App.vue. */
const Page = {
  components: { MarketView },
  setup() {
    useApplyPreferences()
  },
  template: '<MarketView />',
}

afterEach(() => resetMarketStream())

function row(wrapper: Awaited<ReturnType<typeof render>>['wrapper'], symbol: string) {
  return wrapper.get(`tr[data-symbol="${symbol}"]`)
}

describe('MarketView', () => {
  it('asks signed-out visitors to sign in and loads no market data', async () => {
    const market = fakeMarketData()
    const { wrapper } = await render(Page)
    await flushPromises()

    expect(wrapper.get('[data-testid="sign-in-prompt"]').text()).toBe(enUS.market.signInPrompt)
    expect(wrapper.find('table').exists()).toBe(false)
    expect(market.requests).toEqual([])
  })

  it('lists the pairs with the snapshot, then live prices from the stream', async () => {
    const market = fakeMarketData()
    const { wrapper } = await render(Page)
    signIn()
    await vi.waitFor(async () => {
      await flushPromises()
      expect(wrapper.findAll('tbody tr[data-symbol]')).toHaveLength(5)
    })
    await vi.waitFor(async () => {
      await flushPromises()
      expect(row(wrapper, 'BTC/USD').get('[data-testid="price"]').text()).toBe('97,123.45')
    })
    expect(row(wrapper, 'DOGE/USD').get('[data-testid="price"]').text()).toBe('0.3812')
    expect(row(wrapper, 'BTC/USD').get('[data-testid="change"]').text()).toBe('+0.50%')
    expect(wrapper.findAll('[data-testid="sparkline"] polyline')).toHaveLength(5)

    await vi.waitFor(() => expect(market.subscribed.flat()).toHaveLength(5))
    expect(market.subscribed.flat()).toEqual(SYMBOLS.map((symbol) => `ticker:${symbol}`))
    await vi.waitFor(() =>
      expect(wrapper.get('[data-testid="stream-status"]').attributes('data-status')).toBe('open'),
    )

    // A burst of tickers ends up as the latest value.
    for (const price of ['97000', '97100', '98000.129']) {
      market.clients[0]!.send(
        JSON.stringify({
          ch: 'ticker:BTC/USD',
          data: { p: price, chg24h: '-2.3456', ts: Date.now() },
        }),
      )
    }
    await vi.waitFor(async () => {
      await flushPromises()
      expect(row(wrapper, 'BTC/USD').get('[data-testid="price"]').text()).toBe('98,000.12')
    })
    expect(row(wrapper, 'BTC/USD').get('[data-testid="change"]').text()).toBe('-2.34%')
  })

  it('shows a dash for a pair without trades yet', async () => {
    fakeMarketData()
    server.use(
      http.get(`${API}/api/market/DOGE-USD/snapshot`, () =>
        HttpResponse.json({
          ...snapshot('DOGE/USD'),
          price: null,
          time: null,
          open24h: null,
          change24h: null,
          changePercent24h: null,
        }),
      ),
    )
    const { wrapper } = await render(Page)
    signIn()
    await vi.waitFor(async () => {
      await flushPromises()
      expect(row(wrapper, 'BTC/USD').get('[data-testid="price"]').text()).toBe('97,123.45')
    })

    expect(row(wrapper, 'DOGE/USD').get('[data-testid="price"]').text()).toBe(enUS.market.noValue)
    expect(row(wrapper, 'DOGE/USD').get('[data-testid="change"]').text()).toBe(enUS.market.noValue)
  })

  it('colors changes by direction and follows the price color preference', async () => {
    fakeMarketData()
    const { wrapper } = await render(Page)
    signIn()
    await vi.waitFor(async () => {
      await flushPromises()
      expect(row(wrapper, 'ETH/USD').get('[data-testid="change"]').text()).toBe('-1.50%')
    })

    const btc = row(wrapper, 'BTC/USD').get('[data-testid="change"]')
    const eth = row(wrapper, 'ETH/USD').get('[data-testid="change"]')
    expect(btc.classes()).toContain('text-up')
    expect(eth.classes()).toContain('text-down')
    // Rising is red by default; the colors come from tokens.css through data-price-color.
    expect(document.documentElement.dataset.priceColor).toBe('red-up')

    const preferences = usePreferencesStore()
    preferences.set({ ...preferences.preferences, priceColor: 'GREEN_UP' })
    await flushPromises()

    expect(document.documentElement.dataset.priceColor).toBe('green-up')
    expect(btc.classes()).toContain('text-up')
  })

  it('unsubscribes when the page is left', async () => {
    const market = fakeMarketData()
    const { wrapper } = await render(Page)
    signIn()
    await vi.waitFor(() => expect(market.subscribed.flat()).toHaveLength(5))

    wrapper.unmount()

    await vi.waitFor(() => expect(market.unsubscribed.flat()).toHaveLength(5))
    expect(market.unsubscribed.flat()).toEqual(
      expect.arrayContaining(SYMBOLS.map((symbol) => `ticker:${symbol}`)),
    )
  })

  it('is translated', async () => {
    fakeMarketData()
    const { wrapper } = await render(Page)
    const preferences = usePreferencesStore()
    preferences.set({ ...preferences.preferences, language: 'zh-CN' })
    signIn()
    await flushPromises()

    expect(wrapper.get('h1').text()).toBe(zhCN.market.title)
    expect(wrapper.text()).toContain(zhCN.market.columns.change24h)
  })
})
