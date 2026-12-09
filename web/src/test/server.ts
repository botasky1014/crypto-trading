import { http, HttpResponse } from 'msw'
import { setupServer } from 'msw/node'

import type { Me, Preferences } from '@/shared/api/me'

export const API = 'http://api.test'

export function sampleMe(preferences: Partial<Preferences> = {}): Me {
  return {
    userId: '8d3c5a4e-0b7f-4c1e-9a8b-2f6d1e0c3b4a',
    username: 'alice',
    email: 'alice@example.com',
    status: 'ACTIVE',
    fundingStatus: 'FUNDED',
    createdAt: '2026-11-30T08:01:01.843660Z',
    preferences: { language: null, theme: null, priceColor: 'RED_UP', ...preferences },
  }
}

/**
 * Mock of the gateway: GET /api/me and PUT /api/me/preferences, as the account service answers;
 * the settings page's reset (never reset) and activity (none) by default.
 */
export const server = setupServer(
  http.get(`${API}/api/me`, () => HttpResponse.json(sampleMe())),
  http.get(`${API}/api/me/reset`, () => HttpResponse.json({ latest: null, nextAvailableAt: null })),
  http.get(`${API}/api/me/activity`, () =>
    HttpResponse.json({ items: [], page: 1, size: 10, total: 0 }),
  ),
  http.put(`${API}/api/me/preferences`, async ({ request }) =>
    HttpResponse.json((await request.json()) as Preferences),
  ),
)
