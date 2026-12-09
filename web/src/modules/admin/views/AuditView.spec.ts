import { flushPromises } from '@vue/test-utils'
import { http, HttpResponse } from 'msw'
import { describe, expect, it, vi } from 'vitest'

import enUS from '@/locales/en-US.json'
import zhCN from '@/locales/zh-CN.json'
import { render } from '@/test/render'
import { API, server } from '@/test/server'

import type { AuditLog } from '../api/audit'
import AuditView from './AuditView.vue'

const CONFIG_UPDATE: AuditLog = {
  eventId: '00000000-0000-4000-8000-000000000001',
  occurredAt: '2026-12-09T03:40:38Z',
  service: 'account',
  action: 'CONFIG_UPDATE',
  resourceType: 'CONFIG',
  resourceId: 'risk.yaml',
  actorType: 'USER',
  actorId: 'admin-sub',
  onBehalfOf: null,
  clientIp: '127.0.0.1',
  userAgent: null,
  traceId: 'abc',
  result: 'SUCCESS',
  errorCode: null,
  before: '{"md5":"m1","content":"risk:\\n  max: 1"}',
  after: '{"content":"risk:\\n  max: 2","md5":"m2"}',
  reason: 'raise the limit',
  partition: 3,
  seq: 42,
}

/** audit-service's search; records the queries the page sent. */
function fakeAudit() {
  const queries: URLSearchParams[] = []
  server.use(
    http.get(`${API}/api/admin/audit-logs`, ({ request }) => {
      queries.push(new URL(request.url).searchParams)
      return HttpResponse.json({ items: [CONFIG_UPDATE], page: 1, size: 20, total: 1 })
    }),
  )
  return queries
}

async function renderPage(locale: 'en-US' | 'zh-CN' = 'en-US') {
  const result = await render(AuditView, { path: '/', signedIn: true, locale })
  await vi.waitFor(async () => {
    await flushPromises()
    expect(result.wrapper.find('[data-testid="audit-row"]').exists()).toBe(true)
  })
  return result
}

describe('AuditView', () => {
  it('lists the records with translated actions', async () => {
    fakeAudit()
    const { wrapper } = await renderPage('zh-CN')

    const row = wrapper.get('[data-testid="audit-row"]')
    expect(row.text()).toContain(zhCN.audit.actions.CONFIG_UPDATE)
    expect(row.text()).toContain('CONFIG risk.yaml')
    expect(row.text()).toContain(zhCN.audit.results.SUCCESS)
  })

  it('sends the filters on search (codes upper-cased, local times as instants)', async () => {
    const queries = fakeAudit()
    const { wrapper } = await renderPage()

    await wrapper.get('#audit-actor').setValue('admin-sub')
    await wrapper.get('#audit-action').setValue('config_update')
    await wrapper.get('#audit-resource-id').setValue('risk.yaml')
    await wrapper.get('#audit-result').setValue('SUCCESS')
    await wrapper.get('#audit-from').setValue('2026-12-09T08:00')
    await flushPromises()
    await wrapper.get('[data-testid="audit-filter"]').trigger('submit')
    await vi.waitFor(() => expect(queries).toHaveLength(2))

    const sent = queries[1]!
    expect(sent.get('actorId')).toBe('admin-sub')
    expect(sent.get('action')).toBe('CONFIG_UPDATE')
    expect(sent.get('resourceId')).toBe('risk.yaml')
    expect(sent.get('result')).toBe('SUCCESS')
    expect(sent.get('from')).toBe(new Date('2026-12-09T08:00').toISOString())
    expect(sent.has('to')).toBe(false)
    expect(sent.get('page')).toBe('1')
  })

  it('reads the records again when the same search is repeated', async () => {
    const queries = fakeAudit()
    const { wrapper } = await renderPage()

    await wrapper.get('[data-testid="audit-filter"]').trigger('submit')
    await vi.waitFor(() => expect(queries).toHaveLength(2))
    await wrapper.get('[data-testid="audit-filter"]').trigger('submit')
    await vi.waitFor(() => expect(queries).toHaveLength(3))
  })

  it('opens a record with its before / after diff', async () => {
    fakeAudit()
    const { wrapper } = await renderPage()

    await wrapper.get('[data-testid="audit-row"]').trigger('click')
    await flushPromises()

    expect(document.body.textContent).toContain(enUS.audit.detail.changes)
    expect(document.querySelector('[data-field="reason"]')?.textContent).toBe('raise the limit')
    const removed = [...document.querySelectorAll('[data-kind="removed"]')].map(
      (l) => l.textContent,
    )
    const added = [...document.querySelectorAll('[data-kind="added"]')].map((l) => l.textContent)
    // The YAML is shown line by line: only the changed line and the md5 differ.
    expect(removed).toEqual(['-       max: 1', '-   "md5": "m1"'])
    expect(added).toEqual(['+       max: 2', '+   "md5": "m2"'])
  })
})
