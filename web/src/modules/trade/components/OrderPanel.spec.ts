import { flushPromises } from '@vue/test-utils'
import { http, HttpResponse, ws } from 'msw'
import { afterEach, describe, expect, it, vi } from 'vitest'

import enUS from '@/locales/en-US.json'
import zhCN from '@/locales/zh-CN.json'
import type { Asset } from '@/modules/market/types'
import type { Order, PlaceOrderRequest } from '@/modules/orders/api/orders'
import { resetMarketStream } from '@/shared/composables/useMarketStream'
import { useToastStore } from '@/shared/stores/toasts'
import { render } from '@/test/render'
import { API, server } from '@/test/server'

import OrderPanel from './OrderPanel.vue'

const BTC: Asset = {
  symbol: 'BTC/USD',
  status: 'ACTIVE',
  minOrderSize: '0.0001',
  qtyIncrement: '0.000001',
  priceIncrement: '0.01',
  minOrderNotional: '10',
  updatedAt: '2026-12-08T00:00:00Z',
}

function order(request: PlaceOrderRequest, changes: Partial<Order> = {}): Order {
  return {
    orderId: 7,
    clientOrderId: 'ct-7',
    symbol: request.symbol,
    side: request.side,
    type: request.type,
    tif: request.tif,
    source: 'MANUAL',
    qty: request.qty,
    notional: request.notional,
    limitPrice: request.limitPrice,
    status: 'FUNDS_FROZEN',
    filledQty: '0',
    avgFillPrice: null,
    rejectReason: null,
    createdAt: '2026-12-08T10:00:00Z',
    ...changes,
  }
}

interface Posted {
  key: string | null
  body: PlaceOrderRequest
}

/** order, ledger and market-data as the gateway serves them; `answer` decides the POST's reply. */
function fakeServer(answer: (posted: Posted, count: number) => Response | Promise<Response>) {
  const posted: Posted[] = []
  server.use(
    http.get(`${API}/api/assets`, () => HttpResponse.json([BTC])),
    http.get(`${API}/api/balances`, () =>
      HttpResponse.json([
        { asset: 'USD', available: '1000', frozen: '0' },
        { asset: 'BTC', available: '0.5', frozen: '0' },
      ]),
    ),
    http.post(`${API}/api/ws-ticket`, () => HttpResponse.json({ ticket: 't', expiresIn: 30 })),
    ws.link('ws://api.test/ws').addEventListener('connection', () => undefined),
    http.post(`${API}/api/orders`, async ({ request }) => {
      const entry = {
        key: request.headers.get('Idempotency-Key'),
        body: (await request.json()) as PlaceOrderRequest,
      }
      posted.push(entry)
      return answer(entry, posted.length)
    }),
  )
  return posted
}

async function renderPanel(locale: 'en-US' | 'zh-CN' = 'en-US') {
  const result = await render(OrderPanel, {
    path: '/trade/BTC-USD',
    signedIn: true,
    locale,
    props: {
      symbol: 'BTC/USD',
      asset: BTC,
      bestAsk: '97010',
      bestBid: '96990',
      lastPrice: '97000.5',
      priceDigits: 2,
    },
  })
  await vi.waitFor(async () => {
    await flushPromises()
    expect(result.wrapper.get('[data-testid="available"]').text()).toBe('1,000.00 USD')
  })
  return result
}

async function type(
  wrapper: Awaited<ReturnType<typeof render>>['wrapper'],
  id: string,
  value: string,
) {
  const input = wrapper.get(`#${id}`)
  await input.setValue(value)
  await flushPromises()
}

afterEach(() => resetMarketStream())

describe('OrderPanel', () => {
  it('places a limit buy at the last price with an Idempotency-Key and shows the estimates', async () => {
    const posted = fakeServer(({ body }) => HttpResponse.json(order(body), { status: 202 }))
    const { wrapper } = await renderPanel()

    // The limit price starts at the last price, on the price grid.
    expect((wrapper.get('#order-price').element as HTMLInputElement).value).toBe('97000.5')
    await type(wrapper, 'order-qty', '0.001')
    expect(wrapper.get('[data-testid="estimated-amount"]').text()).toBe('97.00 USD')
    expect(wrapper.get('[data-testid="estimated-fee"]').text()).toBe('0.000002 BTC')

    await wrapper.get('form').trigger('submit')
    await vi.waitFor(() => expect(posted).toHaveLength(1))
    await flushPromises()

    expect(posted[0]!.body).toEqual({
      symbol: 'BTC/USD',
      side: 'BUY',
      type: 'LIMIT',
      tif: 'GTC',
      qty: '0.001',
      notional: null,
      limitPrice: '97000.5',
    })
    expect(posted[0]!.key).toMatch(/^[0-9a-f-]{36}$/)
    expect(useToastStore().toasts.map((toast) => toast.variant)).toEqual(['success'])
    // The form is cleared for the next order.
    expect((wrapper.get('#order-qty').element as HTMLInputElement).value).toBe('')
  })

  it('places one order however often the button is pressed', async () => {
    let release: () => void = () => undefined
    const answered = new Promise<void>((resolve) => (release = resolve))
    const posted = fakeServer(async ({ body }) => {
      await answered
      return HttpResponse.json(order(body), { status: 202 })
    })
    const { wrapper } = await renderPanel()
    await type(wrapper, 'order-qty', '0.001')

    await wrapper.get('form').trigger('submit')
    await wrapper.get('form').trigger('submit')
    await flushPromises()
    expect(wrapper.get('[data-testid="submit-order"]').attributes('disabled')).toBeDefined()
    await wrapper.get('form').trigger('submit')
    release()
    await vi.waitFor(() => expect(useToastStore().toasts).toHaveLength(1))

    expect(posted).toHaveLength(1)
  })

  it('sends the same key again after a lost answer, a new one for the next order', async () => {
    const posted = fakeServer(({ body }, count) =>
      count === 1 ? HttpResponse.error() : HttpResponse.json(order(body), { status: 202 }),
    )
    const { wrapper } = await renderPanel()
    await type(wrapper, 'order-qty', '0.001')

    await wrapper.get('form').trigger('submit')
    await vi.waitFor(() => expect(useToastStore().toasts).toHaveLength(1))
    expect(useToastStore().toasts[0]!.variant).toBe('error')
    await wrapper.get('form').trigger('submit')
    await vi.waitFor(() => expect(posted).toHaveLength(2))
    await flushPromises()
    await type(wrapper, 'order-qty', '0.002')
    await wrapper.get('form').trigger('submit')
    await vi.waitFor(() => expect(posted).toHaveLength(3))

    expect(posted[1]!.key).toBe(posted[0]!.key)
    expect(posted[2]!.key).not.toBe(posted[0]!.key)
  })

  it('checks the order before sending it', async () => {
    const posted = fakeServer(({ body }) => HttpResponse.json(order(body), { status: 202 }))
    const { wrapper } = await renderPanel()

    await type(wrapper, 'order-qty', '0.0000015')
    await wrapper.get('form').trigger('submit')
    await flushPromises()
    expect(wrapper.get('[data-testid="error-qty"]').text()).toBe(
      enUS.trade.orderForm.errors.qtyIncrement.replace('{increment}', '0.000001'),
    )

    // Leaving the field truncates to the quantity increment.
    await wrapper.get('#order-qty').trigger('blur')
    await flushPromises()
    expect((wrapper.get('#order-qty').element as HTMLInputElement).value).toBe('0.000001')
    expect(wrapper.get('[data-testid="error-qty"]').text()).toContain('0.0001 BTC')

    await type(wrapper, 'order-qty', '0.02')
    await wrapper.get('form').trigger('submit')
    await flushPromises()
    expect(wrapper.get('[data-testid="error-form"]').text()).toBe(
      enUS.trade.orderForm.errors.insufficient.replace('{asset}', 'USD'),
    )
    expect(posted).toHaveLength(0)
  })

  it('sends a market buy by amount', async () => {
    const posted = fakeServer(({ body }) => HttpResponse.json(order(body), { status: 202 }))
    const { wrapper } = await renderPanel()

    await wrapper.get('[data-type="MARKET"]').trigger('click')
    await wrapper.get('[data-mode="NOTIONAL"]').trigger('click')
    await type(wrapper, 'order-notional', '50')
    expect(wrapper.get('[data-testid="estimated-qty"]').text()).toBe('0.000515 BTC')
    await wrapper.get('form').trigger('submit')
    await vi.waitFor(() => expect(posted).toHaveLength(1))

    expect(posted[0]!.body).toMatchObject({
      type: 'MARKET',
      qty: null,
      notional: '50',
      limitPrice: null,
    })
  })

  it('shows why the order was rejected, in Chinese too', async () => {
    fakeServer(({ body }) =>
      HttpResponse.json(order(body, { status: 'REJECTED_LOCAL', rejectReason: 'R04' }), {
        status: 202,
      }),
    )
    const { wrapper } = await renderPanel('zh-CN')
    await wrapper.get('[data-side="SELL"]').trigger('click')
    await type(wrapper, 'order-qty', '0.001')

    await wrapper.get('form').trigger('submit')
    await vi.waitFor(async () => {
      await flushPromises()
      expect(wrapper.find('[data-testid="rejected"]').exists()).toBe(true)
    })

    expect(wrapper.get('[data-testid="rejected"]').text()).toBe(
      zhCN.trade.orderForm.rejected.replace('{reason}', zhCN.orders.rejectReasons.R04),
    )
    expect(wrapper.get('[data-testid="submit-order"]').text()).toBe(
      zhCN.trade.orderForm.submitSell.replace('{asset}', 'BTC'),
    )
    expect(useToastStore().toasts[0]!.description).toBe(zhCN.orders.rejectReasons.R04)
  })
})
