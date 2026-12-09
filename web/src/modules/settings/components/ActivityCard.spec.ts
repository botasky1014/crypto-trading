import { flushPromises } from '@vue/test-utils'
import { http, HttpResponse } from 'msw'
import { describe, expect, it } from 'vitest'

import zhCN from '@/locales/zh-CN.json'
import { render } from '@/test/render'
import { API, server } from '@/test/server'

import type { AuditLog } from '../api/reset'
import ActivityCard from './ActivityCard.vue'

function log(n: number, extra: Partial<AuditLog> = {}): AuditLog {
  return {
    eventId: `00000000-0000-4000-8000-${String(n).padStart(12, '0')}`,
    occurredAt: '2026-12-09T03:40:38Z',
    service: 'order',
    action: 'ORDER_CREATE',
    resourceType: 'ORDER',
    resourceId: String(n),
    actorType: 'USER',
    actorId: 'sub-1',
    onBehalfOf: null,
    clientIp: null,
    userAgent: null,
    traceId: null,
    result: 'SUCCESS',
    errorCode: null,
    before: null,
    after: null,
    reason: null,
    partition: 0,
    seq: n,
    ...extra,
  }
}

describe('ActivityCard', () => {
  it('lists my records with translated actions and pages through them', async () => {
    const pages: string[] = []
    server.use(
      http.get(`${API}/api/me/activity`, ({ request }) => {
        const page = new URL(request.url).searchParams.get('page')!
        pages.push(page)
        return HttpResponse.json({
          items:
            page === '1'
              ? [
                  log(1),
                  log(2, {
                    action: 'ACCOUNT_RESET',
                    actorId: 'system:account-reset',
                    onBehalfOf: 'sub-1',
                    result: 'FAILURE',
                  }),
                ]
              : [log(3)],
          page: Number(page),
          size: 10,
          total: 11,
        })
      }),
    )
    const { wrapper } = await render(ActivityCard, { signedIn: true, locale: 'zh-CN' })
    await flushPromises()

    const rows = wrapper.findAll('[data-testid="activity-row"]')
    expect(rows).toHaveLength(2)
    expect(rows[0]!.text()).toContain(zhCN.audit.actions.ORDER_CREATE)
    expect(rows[0]!.text()).toContain(zhCN.settings.activity.you)
    expect(rows[1]!.text()).toContain(zhCN.audit.actions.ACCOUNT_RESET)
    expect(rows[1]!.text()).toContain(zhCN.settings.activity.system)
    expect(rows[1]!.text()).toContain(zhCN.audit.results.FAILURE)

    const next = wrapper.findAll('button').find((b) => b.text() === zhCN.common.next)!
    await next.trigger('click')
    await flushPromises()
    expect(pages).toEqual(['1', '2'])
    expect(wrapper.findAll('[data-testid="activity-row"]')).toHaveLength(1)
  })

  it('says when there is nothing yet', async () => {
    const { wrapper } = await render(ActivityCard, { signedIn: true })
    await flushPromises()

    expect(wrapper.find('[data-testid="activity-empty"]').exists()).toBe(true)
  })
})
