import { flushPromises } from '@vue/test-utils'
import { http, HttpResponse } from 'msw'
import { describe, expect, it, vi } from 'vitest'

import enUS from '@/locales/en-US.json'
import { render } from '@/test/render'
import { API, server } from '@/test/server'

import type { Config, ConfigSummary } from '../api/configs'
import ConfigsView from './ConfigsView.vue'

const LIST: ConfigSummary[] = [
  { dataId: 'risk.yaml', exists: true, md5: 'm1', modifiedAt: '2026-12-09T03:40:38Z' },
  { dataId: 'order.yaml', exists: false, md5: null, modifiedAt: null },
]
const RISK: Config = {
  dataId: 'risk.yaml',
  content: 'risk:\n  max: 1\n',
  md5: 'm1',
  modifiedAt: '2026-12-09T03:40:38Z',
}

/** account's config API; `put` answers a save, the bodies are recorded. */
function fakeAccount(put: (body: unknown) => Response) {
  const saved: unknown[] = []
  server.use(
    http.get(`${API}/api/admin/configs`, () => HttpResponse.json(LIST)),
    http.get(`${API}/api/admin/configs/risk.yaml`, () => HttpResponse.json(RISK)),
    http.put(`${API}/api/admin/configs/risk.yaml`, async ({ request }) => {
      const body = await request.json()
      saved.push(body)
      return put(body)
    }),
  )
  return saved
}

async function openRisk() {
  const result = await render(ConfigsView, { path: '/', signedIn: true })
  await vi.waitFor(async () => {
    await flushPromises()
    expect(result.wrapper.find('[data-data-id="risk.yaml"]').exists()).toBe(true)
  })
  await result.wrapper.get('[data-data-id="risk.yaml"]').trigger('click')
  await vi.waitFor(async () => {
    await flushPromises()
    expect(result.wrapper.find('[data-testid="config-content"]').exists()).toBe(true)
  })
  return result
}

async function edit(wrapper: Awaited<ReturnType<typeof render>>['wrapper'], content: string) {
  await wrapper.get('[data-testid="config-content"]').setValue(content)
  await flushPromises()
}

describe('ConfigsView', () => {
  it('previews the changes and saves with the md5 read and a reason', async () => {
    const saved = fakeAccount(() =>
      HttpResponse.json({ ...RISK, content: 'risk:\n  max: 2\n', md5: 'm2' }),
    )
    const { wrapper } = await openRisk()

    expect(wrapper.get('[data-testid="config-save"]').attributes('disabled')).toBeDefined()
    await edit(wrapper, 'risk:\n  max: 2\n')

    expect(wrapper.findAll('[data-kind="removed"]').map((l) => l.text())).toEqual(['-   max: 1'])
    expect(wrapper.findAll('[data-kind="added"]').map((l) => l.text())).toEqual(['+   max: 2'])
    // Another config cannot be picked with unsaved changes.
    expect(wrapper.get('[data-data-id="order.yaml"]').attributes('disabled')).toBeDefined()

    // No reason: nothing is sent.
    await wrapper.get('form').trigger('submit')
    await flushPromises()
    expect(wrapper.text()).toContain(enUS.admin.reasonRequired)
    expect(saved).toHaveLength(0)

    await wrapper.get('[data-testid="config-reason"]').setValue('raise the limit')
    await flushPromises()
    await wrapper.get('form').trigger('submit')
    await vi.waitFor(() => expect(saved).toHaveLength(1))
    expect(saved[0]).toEqual({ content: 'risk:\n  max: 2\n', reason: 'raise the limit', md5: 'm1' })
    await vi.waitFor(async () => {
      await flushPromises()
      expect(wrapper.find('[data-testid="diff-unchanged"]').exists()).toBe(true)
    })
  })

  it('offers to load the latest version when someone changed the config meanwhile', async () => {
    fakeAccount(() =>
      HttpResponse.json(
        { status: 409, code: 'CONFIG_CHANGED' },
        { status: 409, headers: { 'Content-Type': 'application/problem+json' } },
      ),
    )
    const { wrapper } = await openRisk()

    await edit(wrapper, 'risk:\n  max: 3\n')
    await wrapper.get('[data-testid="config-reason"]').setValue('raise')
    await flushPromises()
    await wrapper.get('form').trigger('submit')
    await vi.waitFor(async () => {
      await flushPromises()
      expect(wrapper.text()).toContain(enUS.errors.CONFIG_CHANGED)
    })
    expect(wrapper.find('[data-testid="config-reload"]').exists()).toBe(true)
  })

  it('undoes the edits', async () => {
    fakeAccount(() => HttpResponse.json(RISK))
    const { wrapper } = await openRisk()

    await edit(wrapper, 'other: 1\n')
    await wrapper.get('[data-testid="config-undo"]').trigger('click')
    await flushPromises()

    expect(
      (wrapper.get('[data-testid="config-content"]').element as HTMLTextAreaElement).value,
    ).toBe(RISK.content)
    expect(wrapper.find('[data-testid="diff-unchanged"]').exists()).toBe(true)
  })
})
