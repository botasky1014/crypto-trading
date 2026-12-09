import { flushPromises } from '@vue/test-utils'
import { http, HttpResponse, ws } from 'msw'
import { afterEach, describe, expect, it, vi } from 'vitest'

import enUS from '@/locales/en-US.json'
import zhCN from '@/locales/zh-CN.json'
import type { Asset } from '@/modules/market/types'
import { sampleOrder } from '@/modules/orders/testOrders'
import { resetMarketStream } from '@/shared/composables/useMarketStream'
import { useToastStore } from '@/shared/stores/toasts'
import { render } from '@/test/render'
import { API, server } from '@/test/server'

import type { Signal, Strategy, StrategyTypeInfo } from '../api/strategies'
import StrategiesView from './StrategiesView.vue'

const DECIMAL = '^(0|[1-9][0-9]{0,11})(\\.[0-9]{1,18})?$'
const TYPES: StrategyTypeInfo[] = [
  {
    type: 'MA_CROSS',
    paramsSchema: {
      required: ['timeframe', 'fastPeriod', 'slowPeriod', 'amount'],
      properties: {
        timeframe: { type: 'string', enum: ['1m', '5m', '15m', '1h', '1d'] },
        fastPeriod: { type: 'integer', minimum: 2, maximum: 50 },
        slowPeriod: { type: 'integer', minimum: 3, maximum: 200 },
        amount: { type: 'string', pattern: DECIMAL },
      },
    },
  },
  {
    type: 'GRID',
    paramsSchema: {
      required: ['lowerPrice', 'upperPrice', 'gridCount', 'qtyPerGrid'],
      properties: {
        lowerPrice: { type: 'string', pattern: DECIMAL },
        upperPrice: { type: 'string', pattern: DECIMAL },
        gridCount: { type: 'integer', minimum: 2, maximum: 50 },
        qtyPerGrid: { type: 'string', pattern: DECIMAL },
      },
    },
  },
  {
    type: 'DCA',
    paramsSchema: {
      required: ['interval', 'amount'],
      properties: {
        interval: { type: 'string', enum: ['1h', '1d', '1w'] },
        amount: { type: 'string', pattern: DECIMAL },
      },
    },
  },
]
const BTC: Asset = {
  symbol: 'BTC/USD',
  status: 'ACTIVE',
  minOrderSize: '0.0001',
  qtyIncrement: '0.000001',
  priceIncrement: '0.01',
  minOrderNotional: '10',
  updatedAt: '2026-12-08T00:00:00Z',
}

function strategy(overrides: Partial<Strategy> = {}): Strategy {
  return {
    id: 8,
    type: 'DCA',
    symbol: 'BTC/USD',
    params: { interval: '1h', amount: '15' },
    status: 'PAUSED',
    nextRunAt: null,
    startedAt: null,
    pausedAt: null,
    createdAt: '2026-12-09T08:00:00Z',
    updatedAt: '2026-12-09T08:00:00Z',
    signalCount: 0,
    ...overrides,
  }
}

const SIGNAL: Signal = {
  id: '1ceefb15-71ea-35d0-9209-de27f14e873a',
  action: 'BUY',
  side: 'BUY',
  orderType: 'MARKET',
  qty: null,
  notional: '15',
  limitPrice: null,
  reason: 'scheduled buy every 1h',
  triggeredAt: '2026-12-09T11:45:29Z',
  orderId: 74,
  orderStatus: 'FILLED',
}

/** strategy's API over a list the test can change; requests recorded. */
function fakeStrategy(list: Strategy[]) {
  const calls = { creates: [] as unknown[], starts: [] as number[], deletes: [] as number[] }
  let start: () => Response = () => HttpResponse.json(list[0])
  let create: (body: unknown) => Response = (body) =>
    HttpResponse.json(strategy({ id: 20, ...(body as object) }), { status: 201 })
  server.use(
    http.get(`${API}/api/assets`, () => HttpResponse.json([BTC])),
    http.post(`${API}/api/ws-ticket`, () => HttpResponse.json({ ticket: 't', expiresIn: 30 })),
    ws.link('ws://api.test/ws').addEventListener('connection', () => {}),
    http.get(`${API}/api/strategies/types`, () => HttpResponse.json(TYPES)),
    http.get(`${API}/api/strategies`, () => HttpResponse.json(list)),
    http.post(`${API}/api/strategies`, async ({ request }) => {
      const body = await request.json()
      calls.creates.push(body)
      return create(body)
    }),
    http.post(`${API}/api/strategies/:id/start`, ({ params }) => {
      calls.starts.push(Number(params.id))
      return start()
    }),
    http.delete(`${API}/api/strategies/:id`, ({ params }) => {
      calls.deletes.push(Number(params.id))
      return new HttpResponse(null, { status: 204 })
    }),
    http.get(`${API}/api/strategies/:id/signals`, () =>
      HttpResponse.json({ items: [SIGNAL], page: 1, size: 10, total: 1 }),
    ),
    http.get(`${API}/api/orders/74`, () =>
      HttpResponse.json({
        ...sampleOrder({ orderId: 74, status: 'FILLED', source: 'STRATEGY' }),
        fills: [],
      }),
    ),
  )
  return {
    calls,
    onStart: (answer: () => Response) => (start = answer),
    onCreate: (answer: (body: unknown) => Response) => (create = answer),
  }
}

async function renderPage(locale: 'en-US' | 'zh-CN' = 'en-US') {
  const result = await render(StrategiesView, { path: '/strategies', signedIn: true, locale })
  await flushPromises()
  return result
}

function field(id: string): HTMLInputElement | HTMLSelectElement {
  return document.getElementById(id) as HTMLInputElement | HTMLSelectElement
}

async function enter(id: string, value: string) {
  const element = field(id)
  element.value = value
  element.dispatchEvent(new Event(element instanceof HTMLSelectElement ? 'change' : 'input'))
  await flushPromises()
}

async function submitForm() {
  document
    .querySelector('[data-testid="create-strategy-form"]')!
    .dispatchEvent(new Event('submit', { cancelable: true }))
  await flushPromises()
}

afterEach(() => resetMarketStream())

describe('StrategiesView', () => {
  it('lists the strategies with their parameters, status and signals', async () => {
    fakeStrategy([
      strategy({ status: 'RUNNING', signalCount: 3 }),
      strategy({
        id: 9,
        type: 'GRID',
        params: { lowerPrice: '44700', upperPrice: '45300', gridCount: 6, qtyPerGrid: '0.0005' },
      }),
    ])
    const { wrapper } = await renderPage()

    const rows = wrapper.findAll('[data-strategy-id]')
    expect(rows).toHaveLength(2)
    expect(rows[0]!.text()).toContain(enUS.strategies.types.DCA)
    expect(rows[0]!.get('[data-testid="strategy-params"]').text()).toContain('Amount per buy (USD)')
    expect(rows[0]!.text()).toContain(enUS.strategies.options['1h'])
    expect(rows[0]!.get('[data-testid="strategy-status"]').text()).toBe(
      enUS.strategies.status.RUNNING,
    )
    expect(rows[0]!.get('[data-testid="signal-count"]').text()).toBe('3')
    expect(rows[0]!.find('[data-testid="pause"]').exists()).toBe(true)
    // Only a paused one can be deleted.
    expect(rows[0]!.find('[data-testid="delete"]').exists()).toBe(false)
    expect(rows[1]!.text()).toContain('Quantity per grid (BTC)')
    expect(rows[1]!.find('[data-testid="start"]').exists()).toBe(true)
  })

  it('creates a strategy from the form built from its schema', async () => {
    const api = fakeStrategy([])
    const { wrapper } = await renderPage()
    expect(wrapper.find('[data-testid="strategies-empty"]').exists()).toBe(true)

    await wrapper.get('[data-testid="new-strategy"]').trigger('click')
    await flushPromises()
    await enter('strategy-type', 'DCA')
    expect(field('param-interval').value).toBe('1h')
    await submitForm()

    // Checked before sending: nothing sent.
    expect(document.querySelector('[data-testid="error-amount"]')?.textContent).toContain(
      enUS.strategies.rules.required,
    )
    expect(api.calls.creates).toHaveLength(0)

    await enter('param-interval', '1d')
    await enter('param-amount', '25')
    await submitForm()

    await vi.waitFor(() =>
      expect(api.calls.creates).toEqual([
        { type: 'DCA', symbol: 'BTC/USD', params: { interval: '1d', amount: '25' } },
      ]),
    )
    await vi.waitFor(() =>
      expect(useToastStore().toasts.map((toast) => toast.title)).toContain(
        enUS.strategies.form.created,
      ),
    )
  })

  it("shows the server's verdict at the field", async () => {
    const api = fakeStrategy([])
    api.onCreate(() =>
      HttpResponse.json(
        {
          status: 400,
          code: 'INVALID_STRATEGY_PARAMS',
          errors: [{ field: 'amount', rule: 'minNotional' }],
        },
        { status: 400 },
      ),
    )
    const { wrapper } = await renderPage()

    await wrapper.get('[data-testid="new-strategy"]').trigger('click')
    await flushPromises()
    await enter('strategy-type', 'DCA')
    await enter('param-amount', '5')
    await submitForm()

    await vi.waitFor(() =>
      expect(document.querySelector('[data-testid="error-amount"]')?.textContent).toContain(
        enUS.strategies.rules.minNotional,
      ),
    )
    // Changing the field clears it.
    await enter('param-amount', '50')
    expect(document.querySelector('[data-testid="error-amount"]')).toBeNull()
  })

  it('tells the user the running limit when it is reached', async () => {
    const api = fakeStrategy([strategy()])
    api.onStart(() =>
      HttpResponse.json({ status: 409, code: 'STRATEGY_LIMIT_REACHED', limit: 5 }, { status: 409 }),
    )
    const { wrapper } = await renderPage()

    await wrapper.get('[data-testid="start"]').trigger('click')

    await vi.waitFor(() =>
      expect(useToastStore().toasts.map((toast) => toast.title)).toContain(
        'At most 5 strategies can run at the same time. Pause one before starting another.',
      ),
    )
    expect(api.calls.starts).toEqual([8])
  })

  it('shows the signals with their orders', async () => {
    fakeStrategy([strategy({ signalCount: 1 })])
    const { wrapper } = await renderPage('zh-CN')

    await wrapper.get('[data-testid="show-signals"]').trigger('click')
    await flushPromises()

    const signals = wrapper.get('[data-testid="signals"]')
    expect(signals.text()).toContain(zhCN.strategies.signals.market)
    expect(signals.get('[data-testid="signal-status"]').text()).toBe(zhCN.orders.status.FILLED)
    await signals.get('[data-testid="signal-order"]').trigger('click')
    await vi.waitFor(() => expect(document.body.textContent).toContain('#74'))
  })

  it('deletes a paused strategy after confirmation', async () => {
    const api = fakeStrategy([strategy()])
    const { wrapper } = await renderPage()

    await wrapper.get('[data-testid="delete"]').trigger('click')
    await flushPromises()
    expect(document.body.textContent).toContain(enUS.strategies.delete.title)
    const confirm = document.querySelectorAll<HTMLButtonElement>('[data-testid="delete-confirm"]')
    confirm[confirm.length - 1]!.click()

    await vi.waitFor(() => expect(api.calls.deletes).toEqual([8]))
  })
})
