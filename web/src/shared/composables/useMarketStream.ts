import type { ShallowRef } from 'vue'
import {
  effectScope,
  type EffectScope,
  type MaybeRefOrGetter,
  shallowRef,
  toValue,
  watch,
} from 'vue'

import { apiBaseUrl, request } from '@/shared/api/http'
import type { marketData } from '@/shared/api/types'
import { useAuthStore } from '@/shared/stores/auth'

/**
 * The browser's one WebSocket to market-data (design.md 7.3, 12.3).
 *
 * - Pages subscribe to channels with {@link useMarketChannel}; channels are reference counted, so
 *   the first user subscribes and the last one unsubscribes.
 * - Messages go into a plain (non-reactive) buffer; once per animation frame the latest message
 *   of each channel is written to that channel's `shallowRef`, so a burst costs one render.
 *   List channels (`trades:`, `user:balances`, `user:orders`) are the exception: their items are joined, so the ref gets every
 *   item that arrived since the previous frame.
 * - The connection opens when a channel is needed and the user is signed in, and closes a while
 *   after the last channel is released or at sign-out. When it drops, it reconnects with a new
 *   ticket (exponential backoff with jitter) and subscribes again.
 */

/** `ticker:<symbol>` data. `chg24h` is the 24-hour change in percent ("1.2300"). */
export interface TickerData {
  p: string
  chg24h: string | null
  ts: number
}

/** `book:<symbol>` data: best levels first, [price, size]. */
export interface BookData {
  bids: [string, string][]
  asks: [string, string][]
  ts: number
}

/** One trade of `trades:<symbol>`; `side` is the taker's side. */
export interface TradeData {
  p: string
  s: string
  side: 'BUY' | 'SELL' | null
  ts: number
}

/** One item of `user:balances`: an asset's balance after a ledger posting (P4-T05). */
export interface BalanceData {
  asset: string
  available: string
  frozen: string
  ts: number
}

/**
 * One item of `user:orders`: an order change from `order.events` (P5-T09). `fill*` only for
 * `OrderFilled`, `rejectReason` only for `OrderRejected`; `ts` is when order produced the event.
 */
export interface OrderData {
  orderId: number
  symbol: string
  side: 'BUY' | 'SELL'
  type: 'MARKET' | 'LIMIT'
  eventType: 'OrderAccepted' | 'OrderRejected' | 'OrderFilled' | 'OrderCanceled' | 'OrderExpired'
  status: string
  filledQty: string
  avgFillPrice: string | null
  fillQty: string | null
  fillPrice: string | null
  rejectReason: string | null
  ts: number
}

/** `bars:<symbol>:<tf>` data; `t` is the start of the bar. */
export interface BarData {
  t: number
  o: string
  h: string
  l: string
  c: string
  v: string
}

export type StreamStatus = 'idle' | 'connecting' | 'open' | 'reconnecting'

type WsTicket = marketData.components['schemas']['WsTicketResponse']

export interface MarketStreamOptions {
  /** Gets a one-time ticket (`POST /api/ws-ticket`). */
  ticket: () => Promise<string>
  /** WebSocket URL for a ticket. */
  url: (ticket: string) => string
  /** Runs a callback before the next repaint. */
  nextFrame?: (callback: () => void) => void
  /** Sends a ping this often; default 15 s. */
  pingInterval?: number
  /** Reconnects when nothing arrived for this long (pongs included); default 40 s. */
  silenceTimeout?: number
  /** Closes the connection this long after the last channel was released; default 10 s. */
  idleTimeout?: number
  /** Reconnect delays: base * 2^attempt, at most max, ±20 %; default 1 s and 30 s. */
  reconnectBase?: number
  reconnectMax?: number
}

const defaultFrame = (callback: () => void) => {
  if (typeof requestAnimationFrame === 'function') requestAnimationFrame(() => callback())
  else setTimeout(callback, 16)
}

export class MarketStream {
  readonly status = shallowRef<StreamStatus>('idle')

  private readonly counts = new Map<string, number>()
  private readonly values = new Map<string, ShallowRef<unknown>>()
  private readonly pending = new Map<string, unknown>()
  private socket: WebSocket | null = null
  private enabled = false
  private attempt = 0
  private flushScheduled = false
  private lastMessageAt = 0
  private connecting = false
  private pingTimer: ReturnType<typeof setInterval> | undefined
  private reconnectTimer: ReturnType<typeof setTimeout> | undefined
  private idleTimer: ReturnType<typeof setTimeout> | undefined

  constructor(private readonly options: MarketStreamOptions) {}

  /** Signed in or not: without a user there is no ticket, so no connection. */
  setEnabled(enabled: boolean) {
    this.enabled = enabled
    if (enabled) this.ensureConnected()
    else this.disconnect()
  }

  /** Starts using a channel; returns the ref with its latest data. */
  acquire<T>(channel: string): Readonly<ShallowRef<T | undefined>> {
    const count = this.counts.get(channel) ?? 0
    this.counts.set(channel, count + 1)
    let value = this.values.get(channel)
    if (!value) {
      value = shallowRef<unknown>(undefined)
      this.values.set(channel, value)
    }
    if (count === 0 && !isUserChannel(channel)) this.send({ op: 'subscribe', channels: [channel] })
    clearTimeout(this.idleTimer)
    this.ensureConnected()
    return value as Readonly<ShallowRef<T | undefined>>
  }

  /** Stops using a channel; the last user unsubscribes it. */
  release(channel: string) {
    const count = this.counts.get(channel) ?? 0
    if (count > 1) {
      this.counts.set(channel, count - 1)
      return
    }
    this.counts.delete(channel)
    this.values.delete(channel)
    this.pending.delete(channel)
    if (!isUserChannel(channel)) this.send({ op: 'unsubscribe', channels: [channel] })
    if (this.counts.size === 0) {
      clearTimeout(this.idleTimer)
      this.idleTimer = setTimeout(() => {
        if (this.counts.size === 0) this.disconnect()
      }, this.options.idleTimeout ?? 10_000)
    }
  }

  /** Channels in use (for tests and diagnostics). */
  channels(): string[] {
    return [...this.counts.keys()]
  }

  /** The browser is online again: do not wait for the backoff. */
  reconnectNow() {
    if (!this.enabled || this.counts.size === 0 || this.socket || this.connecting) return
    clearTimeout(this.reconnectTimer)
    this.attempt = 0
    void this.connect()
  }

  /** Closes the connection and forgets every channel. */
  dispose() {
    this.counts.clear()
    this.values.clear()
    this.pending.clear()
    this.disconnect()
  }

  private ensureConnected() {
    if (!this.enabled || this.counts.size === 0) return
    if (this.socket || this.connecting || this.reconnectTimer !== undefined) return
    void this.connect()
  }

  private async connect() {
    this.reconnectTimer = undefined
    this.connecting = true
    this.status.value = this.attempt === 0 ? 'connecting' : 'reconnecting'
    let ticket: string
    try {
      ticket = await this.options.ticket()
    } catch {
      this.connecting = false
      this.scheduleReconnect()
      return
    }
    this.connecting = false
    if (!this.enabled || this.counts.size === 0 || this.socket) {
      if (!this.socket) this.status.value = 'idle'
      return
    }
    const socket = new WebSocket(this.options.url(ticket))
    this.socket = socket
    socket.onopen = () => {
      this.attempt = 0
      this.status.value = 'open'
      this.lastMessageAt = Date.now()
      const channels = [...this.counts.keys()].filter((channel) => !isUserChannel(channel))
      if (channels.length > 0) socket.send(JSON.stringify({ op: 'subscribe', channels }))
      this.startHeartbeat(socket)
    }
    socket.onmessage = (event: MessageEvent) => {
      this.lastMessageAt = Date.now()
      this.receive(event.data)
    }
    socket.onclose = () => {
      if (this.socket !== socket) return
      this.socket = null
      clearInterval(this.pingTimer)
      if (this.enabled && this.counts.size > 0) this.scheduleReconnect()
      else this.status.value = 'idle'
    }
  }

  private receive(data: unknown) {
    if (typeof data !== 'string') return
    let message: { ch?: unknown; data?: unknown; op?: unknown; code?: unknown }
    try {
      message = JSON.parse(data) as typeof message
    } catch {
      return
    }
    if (typeof message.ch === 'string') {
      if (!this.values.has(message.ch)) return
      if (isListChannel(message.ch)) {
        const earlier = this.pending.get(message.ch)
        const items = Array.isArray(earlier) ? earlier : []
        const arrived = Array.isArray(message.data) ? (message.data as unknown[]) : [message.data]
        this.pending.set(message.ch, [...items, ...arrived])
      } else {
        this.pending.set(message.ch, message.data)
      }
      this.scheduleFlush()
    } else if (message.op === 'error') {
      console.warn('Market stream rejected a request', message)
    }
  }

  private scheduleFlush() {
    if (this.flushScheduled) return
    this.flushScheduled = true
    ;(this.options.nextFrame ?? defaultFrame)(() => {
      this.flushScheduled = false
      for (const [channel, data] of this.pending) {
        const value = this.values.get(channel)
        if (value) value.value = data
      }
      this.pending.clear()
    })
  }

  private startHeartbeat(socket: WebSocket) {
    clearInterval(this.pingTimer)
    const silence = this.options.silenceTimeout ?? 40_000
    this.pingTimer = setInterval(() => {
      if (Date.now() - this.lastMessageAt > silence) {
        // A dead connection (e.g. the network went away) may never report its close.
        this.drop(socket)
        return
      }
      socket.send(JSON.stringify({ op: 'ping' }))
    }, this.options.pingInterval ?? 15_000)
  }

  /** Gives up a connection without waiting for its close handshake, then reconnects. */
  private drop(socket: WebSocket) {
    socket.onclose = null
    socket.close()
    if (this.socket === socket) this.socket = null
    clearInterval(this.pingTimer)
    if (this.enabled && this.counts.size > 0) this.scheduleReconnect()
  }

  private scheduleReconnect() {
    const base = this.options.reconnectBase ?? 1_000
    const max = this.options.reconnectMax ?? 30_000
    const delay = Math.min(max, base * 2 ** this.attempt) * (0.8 + Math.random() * 0.4)
    this.attempt += 1
    this.status.value = 'reconnecting'
    clearTimeout(this.reconnectTimer)
    this.reconnectTimer = setTimeout(() => void this.connect(), delay)
  }

  private send(message: object) {
    if (this.socket?.readyState === WebSocket.OPEN) this.socket.send(JSON.stringify(message))
  }

  private disconnect() {
    clearTimeout(this.reconnectTimer)
    clearTimeout(this.idleTimer)
    clearInterval(this.pingTimer)
    this.reconnectTimer = undefined
    this.attempt = 0
    const socket = this.socket
    this.socket = null
    if (socket) {
      socket.onclose = null
      socket.close(1000)
    }
    this.status.value = 'idle'
  }
}

/**
 * Channels whose messages are new items rather than a latest value: a `trades:` message is a batch,
 * a `user:balances` message is one changed asset (P4-T09), a `user:orders` message one order change
 * (P5-T09); the ref gets every item of the frame.
 */
export function isListChannel(channel: string): boolean {
  return channel.startsWith('trades:') || channel === 'user:balances' || channel === 'user:orders'
}

/** The user's private channels: every connection gets them without subscribing (design.md 7.3). */
export function isUserChannel(channel: string): boolean {
  return channel.startsWith('user:')
}

/** `ws://` / `wss://` URL of the gateway's `/ws`. */
export function webSocketUrl(ticket: string, base = apiBaseUrl()): string {
  const origin = base || window.location.origin
  return `${origin.replace(/^http/, 'ws')}/ws?ticket=${encodeURIComponent(ticket)}`
}

let shared: { stream: MarketStream; scope: EffectScope; online: () => void } | null = null

/** The app's stream, created on first use and connected while the user is signed in. */
export function useMarketStream(): MarketStream {
  if (!shared) {
    const stream = new MarketStream({
      ticket: async () => (await request<WsTicket>('/api/ws-ticket', { method: 'POST' })).ticket,
      url: (ticket) => webSocketUrl(ticket),
    })
    const auth = useAuthStore()
    const scope = effectScope(true)
    scope.run(() => {
      watch(
        () => auth.isAuthenticated,
        (signedIn) => stream.setEnabled(signedIn),
        { immediate: true },
      )
    })
    const online = () => stream.reconnectNow()
    window.addEventListener('online', online)
    shared = { stream, scope, online }
  }
  return shared.stream
}

/** For tests: closes the shared stream. */
export function resetMarketStream() {
  if (!shared) return
  shared.stream.dispose()
  shared.scope.stop()
  window.removeEventListener('online', shared.online)
  shared = null
}

/**
 * The latest data of a channel, e.g. `useMarketChannel<TickerData>(() => 'ticker:BTC/USD')`;
 * `undefined` until the first message. Subscribes while the calling component (or scope) lives
 * and follows a channel that changes; `null` subscribes to nothing.
 */
export function useMarketChannel<T>(
  channel: MaybeRefOrGetter<string | null>,
): Readonly<ShallowRef<T | undefined>> {
  const stream = useMarketStream()
  const value = shallowRef<T | undefined>(undefined)
  watch(
    () => toValue(channel),
    (name, _previous, onCleanup) => {
      value.value = undefined
      if (!name) return
      const source = stream.acquire<T>(name)
      const stop = watch(source, (data) => (value.value = data), { immediate: true })
      onCleanup(() => {
        stop()
        stream.release(name)
      })
    },
    { immediate: true },
  )
  return value
}
