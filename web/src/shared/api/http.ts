/**
 * HTTP client for the gateway (design.md 8.2). Adds the access token, retries once after renewing
 * the token when the gateway answers 401, and turns error responses into {@link ApiError} with the
 * Problem Details `code` (design.md 7.1), which the UI translates as `errors.<code>`.
 */

/** Client-side code for a request that never got an answer (offline, gateway down, CORS). */
export const NETWORK_ERROR = 'NETWORK_ERROR'

export class ApiError extends Error {
  constructor(
    readonly status: number,
    readonly code: string,
    readonly traceId?: string,
    readonly detail?: string,
    /** Other fields of the Problem Details, e.g. `errors` of a validation failure or `limit`. */
    readonly properties: Readonly<Record<string, unknown>> = {},
  ) {
    super(detail ?? code)
    this.name = 'ApiError'
  }
}

/** Where the client gets tokens from; set once at startup (the auth store). */
export interface TokenSource {
  /** The current access token, or null when signed out. */
  accessToken(): Promise<string | null>
  /** Renews the token (refresh token grant); null when that is not possible. */
  renew(): Promise<string | null>
}

const signedOut: TokenSource = {
  accessToken: async () => null,
  renew: async () => null,
}

let tokenSource: TokenSource = signedOut

export function setTokenSource(source: TokenSource | null) {
  tokenSource = source ?? signedOut
}

let baseUrl = import.meta.env.VITE_API_BASE_URL ?? ''

/** For tests. */
export function setBaseUrl(url: string) {
  baseUrl = url
}

/** Origin of the gateway ('' = same origin as the page). */
export function apiBaseUrl(): string {
  return baseUrl
}

export interface RequestOptions {
  method?: 'GET' | 'POST' | 'PUT' | 'PATCH' | 'DELETE'
  body?: unknown
  signal?: AbortSignal
  /** Extra request headers, e.g. `Idempotency-Key`. */
  headers?: Record<string, string>
}

export async function request<T>(path: string, options: RequestOptions = {}): Promise<T> {
  const send = async (token: string | null): Promise<Response> => {
    const headers: Record<string, string> = { Accept: 'application/json', ...options.headers }
    if (options.body !== undefined) headers['Content-Type'] = 'application/json'
    if (token) headers.Authorization = `Bearer ${token}`
    try {
      return await fetch(`${baseUrl}${path}`, {
        method: options.method ?? 'GET',
        headers,
        body: options.body === undefined ? undefined : JSON.stringify(options.body),
        signal: options.signal,
      })
    } catch (error) {
      if (error instanceof DOMException && error.name === 'AbortError') throw error
      throw new ApiError(0, NETWORK_ERROR)
    }
  }

  const token = await tokenSource.accessToken()
  let response = await send(token)
  if (response.status === 401 && token) {
    // The token may have expired in the meantime: renew once and retry.
    const renewed = await tokenSource.renew()
    if (renewed) response = await send(renewed)
  }
  if (!response.ok) throw await toApiError(response)
  if (response.status === 204) return undefined as T
  return (await response.json()) as T
}

async function toApiError(response: Response): Promise<ApiError> {
  let body: Record<string, unknown> = {}
  try {
    body = (await response.json()) as Record<string, unknown>
  } catch {
    // Not JSON (e.g. a proxy error page): fall back to the status.
  }
  const code = typeof body.code === 'string' ? body.code : statusCode(response.status)
  return new ApiError(
    response.status,
    code,
    typeof body.traceId === 'string' ? body.traceId : undefined,
    typeof body.detail === 'string' ? body.detail : undefined,
    extraProperties(body),
  )
}

const STANDARD_FIELDS = new Set([
  'type',
  'title',
  'status',
  'detail',
  'instance',
  'code',
  'traceId',
])

function extraProperties(body: Record<string, unknown>): Record<string, unknown> {
  return Object.fromEntries(Object.entries(body).filter(([key]) => !STANDARD_FIELDS.has(key)))
}

/** Same mapping as the backend's CommonErrorCode.fromHttpStatus, for bodies without a code. */
function statusCode(status: number): string {
  const codes: Record<number, string> = {
    400: 'BAD_REQUEST',
    401: 'UNAUTHORIZED',
    403: 'FORBIDDEN',
    404: 'NOT_FOUND',
    409: 'CONFLICT',
    429: 'TOO_MANY_REQUESTS',
    503: 'SERVICE_UNAVAILABLE',
  }
  return codes[status] ?? (status >= 400 && status < 500 ? 'BAD_REQUEST' : 'INTERNAL_ERROR')
}
