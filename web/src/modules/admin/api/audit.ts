import { keepPreviousData, useQuery } from '@tanstack/vue-query'
import type { MaybeRefOrGetter } from 'vue'
import { toValue } from 'vue'

import { request } from '@/shared/api/http'
import type { auditService } from '@/shared/api/types'

// Types generated from audit-service's OpenAPI document (`pnpm gen:api`).
type Schemas = auditService.components['schemas']

export type AuditLog = Schemas['AuditLogView']
export type AuditLogPage = Schemas['PageResponseAuditLogView']
export type AuditResult = 'SUCCESS' | 'FAILURE' | 'DENIED'

/**
 * Filters of `GET /api/admin/audit-logs`; empty ones are left out. `from` is inclusive, `to`
 * exclusive (ISO-8601 instants).
 */
export interface AuditFilter {
  actorId: string
  action: string
  resourceType: string
  resourceId: string
  result: AuditResult | ''
  from: string
  to: string
}

export const EMPTY_AUDIT_FILTER: AuditFilter = {
  actorId: '',
  action: '',
  resourceType: '',
  resourceId: '',
  result: '',
  from: '',
  to: '',
}

/** Rows per page of the audit search. */
export const AUDIT_PAGE_SIZE = 20

const AUDIT_KEY = ['admin', 'audit-logs'] as const

/** The audit search; audit-service records each search as AUDIT_QUERY. */
export function useAuditLogs(
  filter: MaybeRefOrGetter<AuditFilter>,
  page: MaybeRefOrGetter<number>,
) {
  return useQuery({
    queryKey: [...AUDIT_KEY, () => toValue(filter), () => toValue(page)],
    queryFn: ({ signal }) => {
      const query = new URLSearchParams()
      for (const [name, value] of Object.entries(toValue(filter))) {
        const trimmed = String(value).trim()
        if (trimmed) query.set(name, trimmed)
      }
      query.set('page', String(toValue(page)))
      query.set('size', String(AUDIT_PAGE_SIZE))
      return request<AuditLogPage>(`/api/admin/audit-logs?${query}`, { signal })
    },
    placeholderData: keepPreviousData,
  })
}
