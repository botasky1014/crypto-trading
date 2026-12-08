import { flushPromises } from '@vue/test-utils'
import { http, HttpResponse, ws } from 'msw'
import { afterEach, describe, expect, it, vi } from 'vitest'

import enUS from '@/locales/en-US.json'
import zhCN from '@/locales/zh-CN.json'
import type { Asset } from '@/modules/market/types'
import { resetMarketStream } from '@/shared/composables/useMarketStream'
import { useToastStore } from '@/shared/stores/toasts'
import { render } from '@/test/render'
import { API, server } from '@/test/server'

import type { OrderDetail } from '../api/orders'
import { sampleOrder } from '../testOrders'
import OrdersView from './OrdersView.vue'

const BTC: Asset = {
  symbol: 'BTC/USD',
  status: 'ACTIVE',
  minOrderSize: '0.0001',
  qtyIncrement: '0.000001',
  priceIncrement: '0.01',
  minOrderNotional: '10',
  updatedAt: '2026-12-08T00:00:00Z',
}
const ETH: Asset = { ...BTC, symbol: 'ETH/USD', qtyIncrement: '0.001' }

/** 45 orders, newest first; the server pages them like order does. */
const ORDERS = Array.from({ length: 45 }, (_, i) =>
  sampleOrder({
    orderId: 45 - i,
    status: i === 0 ? 'REJECTED_LOCAL' : 'FILLED',
    rejectReason: i === 0 ? 'R05' : null,
    filledQty: i === 0 ? '0' : '0.001',
    avgFillPrice: i === 0 ? null : '42000',
  }),
)

function fakeServer() {
  const queries: URLSearchParams[] = []
  const clients: { send(data: string): void }[] = []
  server.use(
    http.get(`${API}/api/assets`, () => HttpResponse.json([BTC, ETH])),
    http.post(`${API}/api/ws-ticket`, () => HttpResponse.json({ ticket: 't', expiresIn: 30 })),
    ws.link('ws://api.test/ws').addEventListener('connection', ({ client }) => {
      clients.push(client)
    }),
    http.get(`${API}/api/orders`, ({ request }) => {
      const params = new URL(request.url).searchParams
      queries.push(params)
      const page = Number(params.get('page'))
      const size = Number(params.get('size'))
      return HttpResponse.json({
        items: ORDERS.slice((page - 1) * size, page * size),
        page,
        size,
        total: ORDERS.length,
      })
    }),
    http.get(`${API}/api/orders/:id`, ({ params }) =>
      HttpResponse.json({
        order: sampleOrder({ orderId: Number(params.id), status: 'FILLED', filledQty: '0.001' }),
        fills: [
          { qty: '0.0004', price: '41990', filledAt: '2026-12-08T10:00:01Z', recovered: false },
          { qty: '0.0006', price: '42000', filledAt: '2026-12-08T10:00:02Z', recovered: true },
        ],
      } satisfies OrderDetail),
    ),
  )
  const push = (data: unknown) => clients[0]!.send(JSON.stringify({ ch: 'user:orders', data }))
  return { queries, clients, push }
}

async function renderPage(locale: 'en-US' | 'zh-CN' = 'en-US') {
  const result = await render(OrdersView, { path: '/orders', signedIn: true, locale })
  await vi.waitFor(async () => {
    await flushPromises()
    expect(result.wrapper.find('[data-order-id]').exists()).toBe(true)
  })
  return result
}

afterEach(() => resetMarketStream())

describe('OrdersView', () => {
  it('lists the orders newest first, page by page', async () => {
    const fake = fakeServer()
    const { wrapper } = await renderPage()

    expect(wrapper.findAll('[data-order-id]')).toHaveLength(20)
    expect(wrapper.get('[data-order-id="45"]').text()).toContain(enUS.orders.rejectReasons.R05)
    expect(wrapper.get('[data-testid="page-info"]').text()).toBe('Page 1 of 3 · 45 orders')

    await wrapper.get('[data-testid="next-page"]').trigger('click')
    await vi.waitFor(async () => {
      await flushPromises()
      expect(wrapper.find('[data-order-id="25"]').exists()).toBe(true)
    })
    expect(fake.queries.at(-1)!.get('page')).toBe('2')
    expect(fake.queries.at(-1)!.get('size')).toBe('20')
  })

  it('filters by status group and pair, back on the first page', async () => {
    const fake = fakeServer()
    const { wrapper } = await renderPage()
    await wrapper.get('[data-testid="next-page"]').trigger('click')
    await flushPromises()

    await wrapper.get('[data-group="rejected"]').trigger('click')
    await wrapper.get('[data-testid="symbol-filter"]').setValue('ETH/USD')
    await vi.waitFor(async () => {
      await flushPromises()
      expect(fake.queries.at(-1)!.get('symbol')).toBe('ETH/USD')
    })

    const last = fake.queries.at(-1)!
    expect(last.getAll('status')).toEqual(['REJECTED', 'REJECTED_LOCAL'])
    expect(last.get('page')).toBe('1')
  })

  it('shows an order with its fills in the drawer', async () => {
    fakeServer()
    const { wrapper } = await renderPage()

    await wrapper.get('[data-order-id="44"] [data-testid="details"]').trigger('click')
    await vi.waitFor(async () => {
      await flushPromises()
      expect(document.querySelectorAll('[data-testid="fill"]')).toHaveLength(2)
    })
    const drawer = document.querySelector('[data-testid="order-detail"]')!
    expect(drawer.textContent).toContain(enUS.orders.detail.title.replace('{id}', '44'))
    expect(drawer.textContent).toContain(enUS.orders.detail.recovered)
  })

  it('reloads and announces pushed order changes, in Chinese too', async () => {
    const fake = fakeServer()
    await renderPage('zh-CN')
    await vi.waitFor(() => expect(fake.clients).toHaveLength(1))
    const before = fake.queries.length

    fake.push({
      orderId: 46,
      symbol: 'BTC/USD',
      side: 'BUY',
      type: 'MARKET',
      eventType: 'OrderFilled',
      status: 'FILLED',
      filledQty: '0.001',
      avgFillPrice: '42000',
      fillQty: '0.001',
      fillPrice: '42000',
      rejectReason: null,
      ts: 1,
    })
    fake.push({
      orderId: 47,
      symbol: 'BTC/USD',
      side: 'SELL',
      type: 'LIMIT',
      eventType: 'OrderRejected',
      status: 'REJECTED',
      filledQty: '0',
      avgFillPrice: null,
      fillQty: null,
      fillPrice: null,
      rejectReason: 'ALPACA_403',
      ts: 2,
    })

    await vi.waitFor(() => expect(useToastStore().toasts).toHaveLength(2))
    const [filled, rejected] = useToastStore().toasts
    expect(filled!.title).toBe(
      zhCN.orders.toast.filled
        .replace('{id}', '46')
        .replace('{side}', zhCN.orders.side.BUY)
        .replace('{symbol}', 'BTC/USD'),
    )
    expect(filled!.description).toBe(
      zhCN.orders.toast.fill
        .replace('{qty}', '0.001000')
        .replace('{asset}', 'BTC')
        .replace('{price}', '42,000.00'),
    )
    expect(rejected!.description).toBe(
      zhCN.orders.rejectReasons.alpacaStatus.replace('{status}', '403'),
    )
    await vi.waitFor(() => expect(fake.queries.length).toBeGreaterThan(before))
  })
})
