import { describe, expect, it } from 'vitest'

import type { BarData } from '@/shared/composables/useMarketStream'

import { type Candle, CandleModel } from './candles'

const T0 = Date.UTC(2026, 11, 7, 1, 0) / 1000

function candle(minute: number, close: number, seconds = 60): Candle {
  return { time: T0 + minute * seconds, open: close, high: close, low: close, close, volume: 1 }
}

function bar(minute: number, close: string, o = close, h = close, l = close, v = '2'): BarData {
  return { t: (T0 + minute * 60) * 1000, o, h, l, c: close, v }
}

describe('CandleModel', () => {
  it('ignores live data before the history is there', () => {
    const model = new CandleModel('1m')

    expect(model.applyBar(bar(0, '1'))).toEqual({ type: 'none' })
    expect(model.applyTick('1', T0 * 1000)).toEqual({ type: 'none' })
  })

  it('replaces the last history candle with a newer version of the same bar', () => {
    const model = new CandleModel('1m')
    model.reset([candle(0, 1), candle(1, 2)])

    const change = model.applyBar(bar(1, '3', '2', '4', '1'))

    expect(change).toEqual({
      type: 'last',
      candle: { time: T0 + 60, open: 2, high: 4, low: 1, close: 3, volume: 2 },
    })
    expect(model.all()).toHaveLength(2)
  })

  it('appends the next bar and ignores bars older than the history', () => {
    const model = new CandleModel('1m')
    model.reset([candle(5, 1)])

    expect(model.applyBar(bar(6, '2')).type).toBe('last')
    expect(model.applyBar(bar(3, '9')).type).toBe('reset')
    expect(model.all().map((c) => c.time)).toEqual([T0 + 180, T0 + 300, T0 + 360])
  })

  it('moves the current candle with ticks and opens the next period', () => {
    const model = new CandleModel('1m')
    model.reset([candle(0, 100)])

    model.applyTick('105', (T0 + 10) * 1000)
    model.applyTick('95', (T0 + 20) * 1000)
    const next = model.applyTick('101', (T0 + 61) * 1000)

    expect(model.all()[0]).toMatchObject({ high: 105, low: 95, close: 95 })
    expect(next).toEqual({
      type: 'last',
      candle: { time: T0 + 60, open: 101, high: 101, low: 101, close: 101, volume: 0 },
    })
    expect(model.applyTick('1', (T0 - 1) * 1000)).toEqual({ type: 'none' })
  })

  it('lets the bar of a finished minute replace the candle built from ticks', () => {
    const model = new CandleModel('1m')
    model.reset([candle(0, 100)])
    model.applyTick('101', (T0 + 70) * 1000)
    model.applyTick('102', (T0 + 130) * 1000)

    // The minute bar of 01:01 arrives after the 01:02 candle was opened by a tick.
    const change = model.applyBar(bar(1, '101.5', '100.5', '103', '100'))

    expect(change).toEqual({
      type: 'historical',
      candle: { time: T0 + 60, open: 100.5, high: 103, low: 100, close: 101.5, volume: 2 },
    })
    expect(model.all().map((c) => c.time)).toEqual([T0, T0 + 60, T0 + 120])
  })

  it('builds the daily candle from minute bars', () => {
    const day = Date.UTC(2026, 11, 7) / 1000
    const model = new CandleModel('1d')
    model.reset([
      { time: day - 86_400, open: 1, high: 1, low: 1, close: 1, volume: 5 },
      { time: day, open: 10, high: 12, low: 9, close: 11, volume: 7 },
    ])

    model.applyBar(bar(30, '13', '11', '14', '10'))
    const late = model.applyBar(bar(10, '8', '9', '9', '8'))

    expect(late).toEqual({
      type: 'last',
      candle: { time: day, open: 10, high: 14, low: 8, close: 13, volume: 7 },
    })
    // The next day starts with its first minute.
    const nextDay = model.applyBar({
      t: (day + 86_400) * 1000,
      o: '13',
      h: '13',
      l: '12',
      c: '12',
      v: '1',
    })
    expect(nextDay).toEqual({
      type: 'last',
      candle: { time: day + 86_400, open: 13, high: 13, low: 12, close: 12, volume: 1 },
    })
  })

  it('aligns ticks of a daily chart to UTC days', () => {
    const day = Date.UTC(2026, 11, 7) / 1000
    const model = new CandleModel('1d')
    model.reset([{ time: day, open: 10, high: 12, low: 9, close: 11, volume: 7 }])

    const change = model.applyTick('15', (day + 23 * 3600) * 1000)

    expect(change).toEqual({
      type: 'last',
      candle: { time: day, open: 10, high: 15, low: 9, close: 15, volume: 7 },
    })
  })
})
