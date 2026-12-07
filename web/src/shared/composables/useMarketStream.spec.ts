import { ws } from 'msw'
import { afterEach, describe, expect, it, vi } from 'vitest'
import { watch } from 'vue'

import { server } from '@/test/server'

import { type BalanceData, MarketStream, type TickerData, type TradeData } from './useMarketStream'

const link = ws.link('ws://api.test/ws')

/** What the fake market-data saw: tickets of each connection and the client messages. */
interface Recorded {
  tickets: string[]
  received: unknown[]
  clients: { send(data: string): void; close(code?: number): void }[]
}

function fakeServer(): Recorded {
  const recorded: Recorded = { tickets: [], received: [], clients: [] }
  server.use(
    link.addEventListener('connection', ({ client }) => {
      recorded.tickets.push(client.url.searchParams.get('ticket') ?? '')
      recorded.clients.push(client)
      client.addEventListener('message', (event) => {
        recorded.received.push(JSON.parse(String(event.data)))
      })
    }),
  )
  return recorded
}

/** Frames run only when the test says so. */
function frames() {
  const queue: (() => void)[] = []
  return {
    nextFrame: (callback: () => void) => queue.push(callback),
    run: () => queue.splice(0).forEach((callback) => callback()),
  }
}

let ticketCount = 0
const streams: MarketStream[] = []

function createStream(frame = frames()) {
  const stream = new MarketStream({
    ticket: async () => `t${++ticketCount}`,
    url: (ticket) => `ws://api.test/ws?ticket=${ticket}`,
    nextFrame: frame.nextFrame,
    reconnectBase: 10,
    reconnectMax: 20,
    idleTimeout: 0,
  })
  streams.push(stream)
  return stream
}

afterEach(() => {
  streams.splice(0).forEach((stream) => stream.dispose())
})

describe('MarketStream', () => {
  it('connects only when signed in and a channel is needed', async () => {
    const recorded = fakeServer()
    const stream = createStream()

    stream.acquire('ticker:BTC/USD')
    await new Promise((resolve) => setTimeout(resolve, 20))
    expect(recorded.tickets).toEqual([])

    stream.setEnabled(true)
    await vi.waitFor(() => expect(stream.status.value).toBe('open'))
    expect(recorded.tickets).toHaveLength(1)
    await vi.waitFor(() =>
      expect(recorded.received).toEqual([{ op: 'subscribe', channels: ['ticker:BTC/USD'] }]),
    )
  })

  it('counts references: subscribes once and unsubscribes after the last user', async () => {
    const recorded = fakeServer()
    const stream = createStream()
    stream.setEnabled(true)
    stream.acquire('ticker:BTC/USD')
    await vi.waitFor(() => expect(stream.status.value).toBe('open'))

    stream.acquire('ticker:BTC/USD')
    stream.acquire('book:BTC/USD')
    stream.release('ticker:BTC/USD')
    stream.release('book:BTC/USD')
    expect(stream.channels()).toEqual(['ticker:BTC/USD'])
    stream.release('ticker:BTC/USD')

    await vi.waitFor(() =>
      expect(recorded.received).toEqual([
        { op: 'subscribe', channels: ['ticker:BTC/USD'] },
        { op: 'subscribe', channels: ['book:BTC/USD'] },
        { op: 'unsubscribe', channels: ['book:BTC/USD'] },
        { op: 'unsubscribe', channels: ['ticker:BTC/USD'] },
      ]),
    )
    expect(stream.channels()).toEqual([])
  })

  it('applies a burst of messages once per frame, with the latest value', async () => {
    const recorded = fakeServer()
    const frame = frames()
    const stream = createStream(frame)
    stream.setEnabled(true)
    const ticker = stream.acquire<TickerData>('ticker:BTC/USD')
    await vi.waitFor(() => expect(recorded.clients).toHaveLength(1))
    const updates: (TickerData | undefined)[] = []
    watch(ticker, (value) => updates.push(value), { flush: 'sync' })

    for (let i = 1; i <= 10; i++) {
      recorded.clients[0]!.send(
        JSON.stringify({ ch: 'ticker:BTC/USD', data: { p: `${i}`, chg24h: null, ts: i } }),
      )
    }
    await new Promise((resolve) => setTimeout(resolve, 20))
    expect(updates).toEqual([])

    frame.run()

    expect(updates).toEqual([{ p: '10', chg24h: null, ts: 10 }])
  })

  it('joins the batches of a list channel that arrive within one frame', async () => {
    const recorded = fakeServer()
    const frame = frames()
    const stream = createStream(frame)
    stream.setEnabled(true)
    const trades = stream.acquire<TradeData[]>('trades:BTC/USD')
    await vi.waitFor(() => expect(recorded.clients).toHaveLength(1))

    const trade = (p: string): TradeData => ({ p, s: '1', side: 'BUY', ts: 1 })
    recorded.clients[0]!.send(
      JSON.stringify({ ch: 'trades:BTC/USD', data: [trade('1'), trade('2')] }),
    )
    recorded.clients[0]!.send(JSON.stringify({ ch: 'trades:BTC/USD', data: [trade('3')] }))
    await new Promise((resolve) => setTimeout(resolve, 20))
    frame.run()

    expect(trades.value?.map((t) => t.p)).toEqual(['1', '2', '3'])
  })

  it('receives user:balances without subscribing and keeps every change of a frame', async () => {
    const recorded = fakeServer()
    const frame = frames()
    const stream = createStream(frame)
    stream.setEnabled(true)
    const balances = stream.acquire<BalanceData[]>('user:balances')
    stream.acquire('ticker:BTC/USD')
    await vi.waitFor(() => expect(recorded.clients).toHaveLength(1))

    const balance = (asset: string): BalanceData => ({
      asset,
      available: '1',
      frozen: '0',
      ts: 1,
    })
    recorded.clients[0]!.send(JSON.stringify({ ch: 'user:balances', data: balance('USD') }))
    recorded.clients[0]!.send(JSON.stringify({ ch: 'user:balances', data: balance('BTC') }))
    await new Promise((resolve) => setTimeout(resolve, 20))
    frame.run()

    expect(balances.value?.map((b) => b.asset)).toEqual(['USD', 'BTC'])
    stream.release('user:balances')
    stream.release('ticker:BTC/USD')
    await new Promise((resolve) => setTimeout(resolve, 20))
    // Only the market channel is subscribed and unsubscribed; user:* is never sent.
    expect(JSON.stringify(recorded.received)).not.toContain('user:')
    expect(recorded.received).toContainEqual({ op: 'unsubscribe', channels: ['ticker:BTC/USD'] })
  })

  it('ignores channels nobody uses', async () => {
    const recorded = fakeServer()
    const frame = frames()
    const stream = createStream(frame)
    stream.setEnabled(true)
    const ticker = stream.acquire<TickerData>('ticker:BTC/USD')
    await vi.waitFor(() => expect(recorded.clients).toHaveLength(1))

    recorded.clients[0]!.send(JSON.stringify({ ch: 'ticker:ETH/USD', data: { p: '1' } }))
    recorded.clients[0]!.send('not json')
    await new Promise((resolve) => setTimeout(resolve, 20))
    frame.run()

    expect(ticker.value).toBeUndefined()
  })

  it('reconnects with a new ticket and subscribes every channel again', async () => {
    const recorded = fakeServer()
    const stream = createStream()
    stream.setEnabled(true)
    stream.acquire('ticker:BTC/USD')
    stream.acquire('ticker:ETH/USD')
    await vi.waitFor(() => expect(stream.status.value).toBe('open'))

    recorded.clients[0]!.close(1001)

    await vi.waitFor(() => expect(recorded.tickets).toHaveLength(2))
    await vi.waitFor(() => expect(stream.status.value).toBe('open'))
    expect(recorded.tickets[0]).not.toBe(recorded.tickets[1])
    await vi.waitFor(() =>
      expect(recorded.received).toContainEqual({
        op: 'subscribe',
        channels: ['ticker:BTC/USD', 'ticker:ETH/USD'],
      }),
    )
  })

  it('keeps trying when no ticket can be had', async () => {
    fakeServer()
    let calls = 0
    const stream = new MarketStream({
      ticket: async () => {
        calls += 1
        if (calls < 3) throw new Error('offline')
        return 'ok'
      },
      url: (ticket) => `ws://api.test/ws?ticket=${ticket}`,
      reconnectBase: 5,
      reconnectMax: 10,
    })
    streams.push(stream)
    stream.setEnabled(true)
    stream.acquire('ticker:BTC/USD')

    await vi.waitFor(() => expect(stream.status.value).toBe('open'))
    expect(calls).toBe(3)
  })

  it('closes at sign-out', async () => {
    const recorded = fakeServer()
    const stream = createStream()
    stream.setEnabled(true)
    stream.acquire('ticker:BTC/USD')
    await vi.waitFor(() => expect(stream.status.value).toBe('open'))

    stream.setEnabled(false)

    expect(stream.status.value).toBe('idle')
    await new Promise((resolve) => setTimeout(resolve, 50))
    expect(recorded.tickets).toHaveLength(1)
  })
})
