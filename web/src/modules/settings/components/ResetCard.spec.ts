import { flushPromises } from '@vue/test-utils'
import { http, HttpResponse, ws } from 'msw'
import { afterEach, describe, expect, it, vi } from 'vitest'

import enUS from '@/locales/en-US.json'
import { ME_QUERY_KEY } from '@/shared/api/me'
import { resetMarketStream } from '@/shared/composables/useMarketStream'
import { useToastStore } from '@/shared/stores/toasts'
import { render } from '@/test/render'
import { API, sampleMe, server } from '@/test/server'

import type { Reset, ResetInfo } from '../api/reset'
import ResetCard from './ResetCard.vue'

const RUNNING: Reset = {
  resetId: 7,
  status: 'RUNNING',
  step: 'SELL_ASSETS',
  startedAt: '2026-12-09T03:40:38Z',
  finishedAt: null,
  fundingStatus: null,
}
const DONE: Reset = {
  ...RUNNING,
  status: 'DONE',
  step: 'DONE',
  finishedAt: '2026-12-09T03:40:43Z',
  fundingStatus: 'FUNDED',
}
const TOMORROW = new Date(Date.now() + 23 * 3600_000).toISOString()

/** account's reset API: the infos answered in turn (the last one repeats), the starts recorded. */
function fakeAccount(
  infos: ResetInfo[],
  start: () => Response = () => HttpResponse.json(RUNNING, { status: 202 }),
) {
  let reads = 0
  const calls = { starts: 0, me: 0 }
  server.use(
    http.get(`${API}/api/me/reset`, () => {
      const info = infos[Math.min(reads, infos.length - 1)]!
      reads += 1
      return HttpResponse.json(info)
    }),
    http.post(`${API}/api/me/reset`, () => {
      calls.starts += 1
      return start()
    }),
    http.get(`${API}/api/me`, () => {
      calls.me += 1
      return HttpResponse.json(sampleMe())
    }),
    // The RESET_DONE push channel while a reset runs (no message in these tests).
    http.post(`${API}/api/ws-ticket`, () => HttpResponse.json({ ticket: 't', expiresIn: 30 })),
    ws.link('ws://api.test/ws').addEventListener('connection', () => {}),
  )
  return calls
}

/** The confirm button of the open dialog (a closed one may still be in the DOM: no animations here). */
function confirmButton(): HTMLButtonElement {
  const buttons = document.querySelectorAll<HTMLButtonElement>('[data-testid="reset-confirm"]')
  return buttons[buttons.length - 1]!
}

async function renderCard(fundingStatus: 'FUNDED' | 'PENDING' = 'FUNDED') {
  const result = await render(ResetCard, {
    signedIn: true,
    props: { me: { ...sampleMe(), fundingStatus }, pollInterval: 10 },
  })
  await flushPromises()
  return result
}

afterEach(() => resetMarketStream())

describe('ResetCard', () => {
  it('asks for a second confirmation and resets only when confirmed', async () => {
    // Read again after the start: the reset runs.
    const calls = fakeAccount([
      { latest: null, nextAvailableAt: null },
      { latest: RUNNING, nextAvailableAt: TOMORROW },
    ])
    const { wrapper } = await renderCard()

    await wrapper.get('[data-testid="reset-start"]').trigger('click')
    await flushPromises()
    expect(document.body.textContent).toContain(enUS.settings.reset.confirmTitle)
    expect(document.body.textContent).toContain(enUS.settings.reset.effects.assets)
    const cancel = [...document.querySelectorAll('button')].find(
      (button) => button.textContent?.trim() === enUS.common.cancel,
    )!
    cancel.click()
    await flushPromises()
    expect(calls.starts).toBe(0)

    await wrapper.get('[data-testid="reset-start"]').trigger('click')
    await flushPromises()
    confirmButton().click()
    await vi.waitFor(() => expect(calls.starts).toBe(1))
    await vi.waitFor(() =>
      expect(wrapper.find('[data-testid="reset-progress"]').exists()).toBe(true),
    )
  })

  it('shows when the next reset is possible and does not allow one before', async () => {
    fakeAccount([{ latest: DONE, nextAvailableAt: TOMORROW }])
    const { wrapper } = await renderCard()

    expect(wrapper.get('[data-testid="reset-next"]').text()).toContain('Next reset possible at')
    expect(wrapper.find('[data-testid="reset-last"]').exists()).toBe(true)
    expect(wrapper.get('[data-testid="reset-start"]').attributes('disabled')).toBeDefined()
  })

  it('does not allow a reset before the account is opened', async () => {
    fakeAccount([{ latest: null, nextAvailableAt: null }])
    const { wrapper } = await renderCard('PENDING')

    expect(wrapper.text()).toContain(enUS.settings.reset.notOpened)
    expect(wrapper.get('[data-testid="reset-start"]').attributes('disabled')).toBeDefined()
  })

  it('shows the progress while the reset runs and tells the user when it is done', async () => {
    fakeAccount([
      { latest: RUNNING, nextAvailableAt: TOMORROW },
      { latest: RUNNING, nextAvailableAt: TOMORROW },
      { latest: DONE, nextAvailableAt: TOMORROW },
    ])
    const { wrapper, queryClient } = await renderCard()
    queryClient.setQueryData(ME_QUERY_KEY, sampleMe())

    const steps = wrapper.findAll('[data-step]')
    expect(steps.map((step) => step.attributes('data-state'))).toEqual([
      'done',
      'done',
      'current',
      'pending',
      'pending',
      'pending',
    ])
    expect(wrapper.get('[aria-current="step"]').text()).toBe(enUS.settings.reset.steps.SELL_ASSETS)

    await vi.waitFor(async () => {
      await flushPromises()
      expect(wrapper.find('[data-testid="reset-progress"]').exists()).toBe(false)
    })
    expect(useToastStore().toasts.map((toast) => toast.title)).toContain(
      enUS.settings.reset.doneTitle,
    )
    // What the reset changed is read again.
    expect(queryClient.getQueryState(ME_QUERY_KEY)?.isInvalidated).toBe(true)
  })

  it('shows a refusal such as RESET_TOO_SOON', async () => {
    fakeAccount([{ latest: null, nextAvailableAt: null }], () =>
      HttpResponse.json(
        { status: 429, code: 'RESET_TOO_SOON', nextAvailableAt: TOMORROW },
        { status: 429, headers: { 'Content-Type': 'application/problem+json' } },
      ),
    )
    const { wrapper } = await renderCard()

    await wrapper.get('[data-testid="reset-start"]').trigger('click')
    await flushPromises()
    confirmButton().click()
    await vi.waitFor(async () => {
      await flushPromises()
      expect(wrapper.text()).toContain(enUS.errors.RESET_TOO_SOON)
    })
  })
})
