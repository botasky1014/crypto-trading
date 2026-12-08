import { flushPromises } from '@vue/test-utils'
import { http, HttpResponse, ws } from 'msw'
import { afterEach, describe, expect, it, vi } from 'vitest'

import enUS from '@/locales/en-US.json'
import { resetMarketStream } from '@/shared/composables/useMarketStream'
import { useToastStore } from '@/shared/stores/toasts'
import { render } from '@/test/render'
import { API, server } from '@/test/server'

import type { Order } from '../api/orders'
import { sampleOrder } from '../testOrders'
import OpenOrders from './OpenOrders.vue'

function fakeServer(orders: Order[]) {
  const queries: URLSearchParams[] = []
  const canceled: string[] = []
  server.use(
    http.get(`${API}/api/assets`, () => HttpResponse.json([])),
    http.post(`${API}/api/ws-ticket`, () => HttpResponse.json({ ticket: 't', expiresIn: 30 })),
    ws.link('ws://api.test/ws').addEventListener('connection', () => undefined),
    http.get(`${API}/api/orders`, ({ request }) => {
      queries.push(new URL(request.url).searchParams)
      return HttpResponse.json({ items: orders, page: 1, size: 50, total: orders.length })
    }),
    http.delete(`${API}/api/orders/:id`, ({ params }) => {
      canceled.push(String(params.id))
      if (params.id === '3')
        return HttpResponse.json(
          { status: 409, code: 'ORDER_NOT_CANCELABLE', title: 'Conflict' },
          { status: 409 },
        )
      return HttpResponse.json(
        sampleOrder({ orderId: Number(params.id), status: 'CANCEL_REQUESTED' }),
        {
          status: 202,
        },
      )
    }),
  )
  return { queries, canceled }
}

async function renderOpenOrders() {
  const result = await render(OpenOrders, { path: '/trade/BTC-USD', signedIn: true })
  await vi.waitFor(async () => {
    await flushPromises()
    expect(result.wrapper.find('[data-order-id], [data-testid="open-orders-empty"]').exists()).toBe(
      true,
    )
  })
  return result
}

afterEach(() => resetMarketStream())

describe('OpenOrders', () => {
  it('asks for the open statuses and offers cancel only where order allows it', async () => {
    const fake = fakeServer([
      sampleOrder({ orderId: 1, status: 'ACCEPTED' }),
      sampleOrder({ orderId: 2, status: 'SUBMITTING' }),
      sampleOrder({ orderId: 3, status: 'PARTIALLY_FILLED', side: 'SELL' }),
      sampleOrder({ orderId: 4, status: 'CANCEL_REQUESTED' }),
    ])
    const { wrapper } = await renderOpenOrders()

    expect(fake.queries[0]!.getAll('status')).toEqual([
      'NEW',
      'FUNDS_FROZEN',
      'SUBMITTING',
      'UNKNOWN',
      'ACCEPTED',
      'PARTIALLY_FILLED',
      'CANCEL_REQUESTED',
    ])
    const cancelable = wrapper
      .findAll('[data-order-id]')
      .filter((row) => row.find('[data-testid="cancel"]').exists())
      .map((row) => row.attributes('data-order-id'))
    expect(cancelable).toEqual(['1', '3'])
    expect(wrapper.get('[data-order-id="3"] [data-testid="side"]').classes()).toContain('text-down')
    expect(wrapper.get('[data-order-id="1"] [data-testid="side"]').classes()).toContain('text-up')
    expect(wrapper.get('[data-order-id="4"]').text()).toContain(enUS.orders.status.CANCEL_REQUESTED)
  })

  it('cancels an order and says so; a refusal is shown in words', async () => {
    const fake = fakeServer([
      sampleOrder({ orderId: 1, status: 'ACCEPTED' }),
      sampleOrder({ orderId: 3, status: 'ACCEPTED' }),
    ])
    const { wrapper } = await renderOpenOrders()

    await wrapper.get('[data-order-id="1"] [data-testid="cancel"]').trigger('click')
    await vi.waitFor(() => expect(useToastStore().toasts).toHaveLength(1))
    expect(useToastStore().toasts[0]!.title).toBe(
      enUS.orders.toast.cancelRequested.replace('{id}', '1'),
    )
    // The list is loaded again after the cancel.
    await vi.waitFor(() => expect(fake.queries.length).toBeGreaterThan(1))

    await wrapper.get('[data-order-id="3"] [data-testid="cancel"]').trigger('click')
    await vi.waitFor(() => expect(useToastStore().toasts).toHaveLength(2))
    expect(useToastStore().toasts[1]!.variant).toBe('error')
    expect(fake.canceled).toEqual(['1', '3'])
  })

  it('says so when there is nothing open', async () => {
    fakeServer([])
    const { wrapper } = await renderOpenOrders()

    expect(wrapper.get('[data-testid="open-orders-empty"]').text()).toBe(enUS.orders.open.empty)
  })
})
