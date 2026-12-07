import { flushPromises } from '@vue/test-utils'
import { http, HttpResponse } from 'msw'
import { describe, expect, it, vi } from 'vitest'

import enUS from '@/locales/en-US.json'
import zhCN from '@/locales/zh-CN.json'
import { render } from '@/test/render'
import { API, server } from '@/test/server'

import type { PlatformOverview, ReconcileDiff, ReconcileDiffPage } from '../api/admin'
import PlatformView from './PlatformView.vue'

const OVERVIEW: PlatformOverview = {
  assets: [
    {
      asset: 'BTC',
      platformAvailable: '0.500000000000000000',
      platformFrozen: '0.000000000000000000',
      allocated: '0.000000000000000000',
      users: 0,
    },
    {
      asset: 'USD',
      platformAvailable: '95000.000000000000000000',
      platformFrozen: '0.000000000000000000',
      allocated: '5000.000000000000000000',
      users: 5,
    },
  ],
  provisionAmount: '1000.000000000000000000',
  openingsLeft: 95,
  reconcile: { lastRunAt: '2026-12-07T10:00:00Z', lastResult: 'DIFF', openDiffs: 1 },
}

const DIFF: ReconcileDiff = {
  id: 7,
  asset: 'USD',
  localTotal: '100000.000000000000000000',
  remoteTotal: '100012.500000000000000000',
  diff: '12.500000000000000000',
  status: 'OPEN',
  detectedAt: '2026-12-07T09:00:00Z',
  lastSeenAt: '2026-12-07T10:00:00Z',
  reason: null,
  confirmedAt: null,
  confirmedBy: null,
  resolvedAt: null,
}

function page(items: ReconcileDiff[]): ReconcileDiffPage {
  return { items, page: 1, size: 10, total: items.length }
}

/** ledger's admin API; records what the page sent. */
function fakeLedger() {
  const calls = {
    diffQueries: [] as string[],
    confirms: [] as { id: string; body: unknown }[],
    funds: [] as { userId: string; body: unknown }[],
    runs: 0,
  }
  server.use(
    http.get(`${API}/api/admin/platform`, () => HttpResponse.json(OVERVIEW)),
    http.get(`${API}/api/assets`, () => HttpResponse.json([])),
    http.get(`${API}/api/admin/reconcile-diffs`, ({ request }) => {
      const query = new URL(request.url).searchParams
      calls.diffQueries.push(query.toString())
      return HttpResponse.json(page([DIFF]))
    }),
    http.post(`${API}/api/admin/reconcile-diffs/:id/confirm`, async ({ params, request }) => {
      calls.confirms.push({ id: String(params.id), body: await request.json() })
      return HttpResponse.json({ ...DIFF, status: 'CONFIRMED' })
    }),
    http.post(`${API}/api/admin/reconcile/run`, () => {
      calls.runs += 1
      return HttpResponse.json(
        { code: 'RECONCILE_RUNNING', status: 409, traceId: 'abc' },
        { status: 409 },
      )
    }),
    http.post(`${API}/api/admin/users/:userId/funds`, async ({ params, request }) => {
      calls.funds.push({ userId: String(params.userId), body: await request.json() })
      if (params.userId === 'nobody') {
        return HttpResponse.json({ code: 'ACCOUNT_NOT_FOUND', status: 404 }, { status: 404 })
      }
      return HttpResponse.json({
        userId: params.userId,
        asset: 'USD',
        amount: '250',
        txId: '3f1c0d5e-6a7b-4c8d-9e0f-1a2b3c4d5e6f',
        balances: [{ asset: 'USD', available: '1250', frozen: '0' }],
      })
    }),
  )
  return calls
}

async function renderPage(locale: 'en-US' | 'zh-CN' = 'en-US') {
  const result = await render(PlatformView, { path: '/', signedIn: true, locale })
  await vi.waitFor(async () => {
    await flushPromises()
    expect(result.wrapper.find('[data-diff-id]').exists()).toBe(true)
  })
  return result
}

async function settle() {
  await flushPromises()
  await new Promise((resolve) => setTimeout(resolve, 0))
  await flushPromises()
}

describe('PlatformView', () => {
  it('shows the pool, the openings left and the reconciliation state', async () => {
    const calls = fakeLedger()
    const { wrapper } = await renderPage()

    expect(wrapper.get('[data-testid="provision-amount"]').text()).toContain('1,000.00')
    expect(wrapper.get('[data-testid="openings-left"]').text()).toBe('95')
    expect(wrapper.get('[data-testid="last-result"]').text()).toBe(enUS.admin.reconcile.result.DIFF)
    expect(wrapper.get('tr[data-asset="USD"] [data-testid="platform-available"]').text()).toBe(
      '95,000.00',
    )
    expect(wrapper.get('tr[data-asset="USD"] [data-testid="allocated"]').text()).toBe('5,000.00')
    expect(wrapper.findAll('tr[data-asset]').map((row) => row.attributes('data-asset'))).toEqual([
      'USD',
      'BTC',
    ])
    expect(wrapper.get('[data-diff-id="7"]').text()).toContain('12.50')
    expect(calls.diffQueries[0]).toBe('page=1&size=10&status=OPEN')
  })

  it('lists every difference when "All" is chosen', async () => {
    const calls = fakeLedger()
    const { wrapper } = await renderPage()

    const all = wrapper.findAll('button').find((b) => b.text() === enUS.admin.diffs.all)!
    await all.trigger('click')
    await settle()

    expect(calls.diffQueries.at(-1)).toBe('page=1&size=10')
  })

  it('requires a reason to confirm a difference, then books it', async () => {
    const calls = fakeLedger()
    const { wrapper } = await renderPage()

    await wrapper.get('[data-testid="confirm-diff"]').trigger('click')
    await settle()
    const submit = document.querySelector<HTMLButtonElement>('[data-testid="confirm-submit"]')!
    submit.click()
    await settle()
    expect(document.body.textContent).toContain(enUS.admin.reasonRequired)
    expect(calls.confirms).toEqual([])

    const reason = document.querySelector<HTMLTextAreaElement>('#confirm-reason')!
    reason.value = '  Alpaca credited an interest payment  '
    reason.dispatchEvent(new Event('input'))
    // The generated Textarea passes the value on after a tick.
    await settle()
    submit.click()
    await vi.waitFor(() => expect(calls.confirms).toHaveLength(1))
    expect(calls.confirms[0]).toEqual({
      id: '7',
      body: { reason: 'Alpaca credited an interest payment' },
    })
    await settle()
    expect(document.querySelector('#confirm-reason')).toBeNull()
  })

  it('checks the top-up form before sending it', async () => {
    const calls = fakeLedger()
    const { wrapper } = await renderPage('zh-CN')

    await wrapper.get('[data-testid="funds-submit"]').trigger('submit')
    await settle()
    expect(wrapper.text()).toContain(zhCN.admin.funds.userIdRequired)
    expect(wrapper.text()).toContain(zhCN.admin.funds.amountInvalid)
    expect(wrapper.text()).toContain(zhCN.admin.reasonRequired)

    await wrapper.get('#funds-user').setValue('user-1')
    for (const amount of ['0', '-5', '1.234', 'abc']) {
      await wrapper.get('#funds-amount').setValue(amount)
      await wrapper.get('#funds-reason').setValue('Opening failed')
      await wrapper.get('form').trigger('submit')
      await settle()
      expect(wrapper.text()).toContain(zhCN.admin.funds.amountInvalid)
    }
    expect(calls.funds).toEqual([])
  })

  it('tops up a user and shows the new balance', async () => {
    const calls = fakeLedger()
    const { wrapper } = await renderPage()

    await wrapper.get('#funds-user').setValue(' user-1 ')
    await wrapper.get('#funds-amount').setValue('250')
    await wrapper.get('#funds-reason').setValue('Opening failed, platform topped up')
    await wrapper.get('form').trigger('submit')
    await vi.waitFor(async () => {
      await flushPromises()
      expect(wrapper.find('[data-testid="funds-done"]').exists()).toBe(true)
    })

    expect(calls.funds).toEqual([
      { userId: 'user-1', body: { amount: '250', reason: 'Opening failed, platform topped up' } },
    ])
    expect(wrapper.get('[data-testid="funds-done"]').text()).toContain('1,250.00')
  })

  it('translates the API errors', async () => {
    fakeLedger()
    const { wrapper } = await renderPage()

    await wrapper.get('#funds-user').setValue('nobody')
    await wrapper.get('#funds-amount').setValue('10')
    await wrapper.get('#funds-reason').setValue('Test')
    await wrapper.get('form').trigger('submit')
    await vi.waitFor(async () => {
      await flushPromises()
      expect(wrapper.text()).toContain(enUS.errors.ACCOUNT_NOT_FOUND)
    })

    await wrapper.get('[data-testid="run-reconcile"]').trigger('click')
    await vi.waitFor(async () => {
      await flushPromises()
      expect(wrapper.text()).toContain(enUS.errors.RECONCILE_RUNNING)
    })
  })
})
