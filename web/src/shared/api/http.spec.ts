import { http, HttpResponse } from 'msw'
import { describe, expect, it, vi } from 'vitest'

import { API, server } from '@/test/server'

import { ApiError, NETWORK_ERROR, request, setTokenSource } from './http'

describe('request', () => {
  it('sends the access token', async () => {
    let authorization: string | null = null
    server.use(
      http.get(`${API}/api/me`, ({ request }) => {
        authorization = request.headers.get('Authorization')
        return HttpResponse.json({ ok: true })
      }),
    )
    setTokenSource({ accessToken: async () => 'token-1', renew: async () => null })

    await expect(request('/api/me')).resolves.toEqual({ ok: true })
    expect(authorization).toBe('Bearer token-1')
  })

  it('renews the token once on 401 and retries', async () => {
    const seen: (string | null)[] = []
    server.use(
      http.get(`${API}/api/me`, ({ request }) => {
        seen.push(request.headers.get('Authorization'))
        return request.headers.get('Authorization') === 'Bearer fresh'
          ? HttpResponse.json({ ok: true })
          : HttpResponse.json({ code: 'UNAUTHORIZED' }, { status: 401 })
      }),
    )
    const renew = vi.fn(async () => 'fresh')
    setTokenSource({ accessToken: async () => 'stale', renew })

    await expect(request('/api/me')).resolves.toEqual({ ok: true })
    expect(renew).toHaveBeenCalledOnce()
    expect(seen).toEqual(['Bearer stale', 'Bearer fresh'])
  })

  it('gives up when the token cannot be renewed', async () => {
    server.use(
      http.get(`${API}/api/me`, () =>
        HttpResponse.json({ code: 'UNAUTHORIZED', traceId: 't-401' }, { status: 401 }),
      ),
    )
    setTokenSource({ accessToken: async () => 'stale', renew: async () => null })

    await expect(request('/api/me')).rejects.toMatchObject({ status: 401, code: 'UNAUTHORIZED' })
  })

  it('does not renew when signed out', async () => {
    server.use(
      http.get(`${API}/api/me`, () => HttpResponse.json({ code: 'UNAUTHORIZED' }, { status: 401 })),
    )
    const renew = vi.fn(async () => 'fresh')
    setTokenSource({ accessToken: async () => null, renew })

    await expect(request('/api/me')).rejects.toBeInstanceOf(ApiError)
    expect(renew).not.toHaveBeenCalled()
  })

  it('reads code, traceId and detail from Problem Details', async () => {
    server.use(
      http.put(`${API}/api/me/preferences`, () =>
        HttpResponse.json(
          {
            title: 'Bad Request',
            status: 400,
            detail: 'Request validation failed',
            code: 'VALIDATION_FAILED',
            traceId: 'abc123',
            errors: [{ field: 'amount', rule: 'minNotional' }],
          },
          { status: 400, headers: { 'Content-Type': 'application/problem+json' } },
        ),
      ),
    )

    const error = await request('/api/me/preferences', { method: 'PUT', body: {} }).catch((e) => e)
    expect(error).toBeInstanceOf(ApiError)
    expect(error).toMatchObject({
      status: 400,
      code: 'VALIDATION_FAILED',
      traceId: 'abc123',
      detail: 'Request validation failed',
      // Fields beyond the standard ones are kept.
      properties: { errors: [{ field: 'amount', rule: 'minNotional' }] },
    })
  })

  it('derives a code from the status when the body has none', async () => {
    server.use(http.get(`${API}/api/me`, () => new HttpResponse('Bad gateway', { status: 502 })))

    await expect(request('/api/me')).rejects.toMatchObject({ status: 502, code: 'INTERNAL_ERROR' })
  })

  it('reports an unreachable server as NETWORK_ERROR', async () => {
    server.use(http.get(`${API}/api/me`, () => HttpResponse.error()))

    await expect(request('/api/me')).rejects.toMatchObject({ status: 0, code: NETWORK_ERROR })
  })

  it('sends JSON bodies', async () => {
    let body: unknown = null
    let contentType: string | null = null
    server.use(
      http.put(`${API}/api/me/preferences`, async ({ request }) => {
        body = await request.json()
        contentType = request.headers.get('Content-Type')
        return HttpResponse.json(body as object)
      }),
    )

    await request('/api/me/preferences', { method: 'PUT', body: { theme: 'DARK' } })
    expect(body).toEqual({ theme: 'DARK' })
    expect(contentType).toBe('application/json')
  })
})
