import type { BarData } from '@/shared/composables/useMarketStream'

import { TIMEFRAME_SECONDS, type Timeframe } from '../types'

/** One candle as the chart draws it: time in UTC seconds; numbers are only drawn, never added up. */
export interface Candle {
  time: number
  open: number
  high: number
  low: number
  close: number
  volume: number
}

/** What the chart has to do after a change. */
export type CandleChange =
  | { type: 'none' }
  /** Update the last candle or append a newer one (`series.update`). */
  | { type: 'last'; candle: Candle }
  /** Replace an older candle that is already drawn (`series.update(candle, true)`). */
  | { type: 'historical'; candle: Candle }
  /** A candle was inserted between others: draw everything again (`series.setData`). */
  | { type: 'reset' }

/**
 * The candles of one pair and timeframe (design.md 12.1: history first, then live data, without a
 * gap or a jump):
 *
 * - {@link reset} with the history from the REST API;
 * - {@link applyBar} with pushed bars: a bar replaces the candle with the same start (the current
 *   bar is pushed again when it changes); for daily candles the minute bars are merged into the
 *   day's candle (daily bars are not pushed);
 * - {@link applyTick} with each ticker price: moves the current candle (high, low, close) or opens
 *   the next one, so the chart moves before the bar of the period arrives; the bar then replaces
 *   it with the exact values.
 */
export class CandleModel {
  private candles: Candle[] = []
  private ready = false
  /** Daily candles: start of the newest minute merged into each day (a late minute keeps the close). */
  private readonly dayCloseMinute = new Map<number, number>()
  private readonly seconds: number

  constructor(readonly timeframe: Timeframe) {
    this.seconds = TIMEFRAME_SECONDS[timeframe]
  }

  /** The candles, oldest first. */
  all(): readonly Candle[] {
    return this.candles
  }

  isReady(): boolean {
    return this.ready
  }

  /** Starts over with the history; live data before this is ignored. */
  reset(history: Candle[]) {
    this.candles = [...history].sort((a, b) => a.time - b.time)
    this.dayCloseMinute.clear()
    this.ready = true
  }

  applyBar(bar: BarData): CandleChange {
    if (!this.ready) return { type: 'none' }
    if (this.timeframe !== '1d') {
      return this.upsert({
        time: bar.t / 1000,
        open: Number(bar.o),
        high: Number(bar.h),
        low: Number(bar.l),
        close: Number(bar.c),
        volume: Number(bar.v),
      })
    }
    const minute = bar.t / 1000
    const day = this.periodStart(minute)
    const existing = this.find(day)
    if (!existing) {
      if (this.isBeforeLast(day)) return { type: 'none' }
      this.dayCloseMinute.set(day, minute)
      return this.upsert({
        time: day,
        open: Number(bar.o),
        high: Number(bar.h),
        low: Number(bar.l),
        close: Number(bar.c),
        volume: Number(bar.v),
      })
    }
    const newest = minute >= (this.dayCloseMinute.get(day) ?? 0)
    if (newest) this.dayCloseMinute.set(day, minute)
    return this.upsert({
      ...existing,
      high: Math.max(existing.high, Number(bar.h)),
      low: Math.min(existing.low, Number(bar.l)),
      close: newest ? Number(bar.c) : existing.close,
    })
  }

  applyTick(price: string, timestampMs: number): CandleChange {
    if (!this.ready) return { type: 'none' }
    const value = Number(price)
    const period = this.periodStart(timestampMs / 1000)
    const last = this.candles.at(-1)
    if (last && period < last.time) return { type: 'none' }
    if (last && period === last.time) {
      return this.upsert({
        ...last,
        high: Math.max(last.high, value),
        low: Math.min(last.low, value),
        close: value,
      })
    }
    return this.upsert({
      time: period,
      open: value,
      high: value,
      low: value,
      close: value,
      volume: 0,
    })
  }

  private periodStart(seconds: number): number {
    return Math.floor(seconds / this.seconds) * this.seconds
  }

  private find(time: number): Candle | undefined {
    for (let i = this.candles.length - 1; i >= 0; i--) {
      const candle = this.candles[i]!
      if (candle.time === time) return candle
      if (candle.time < time) return undefined
    }
    return undefined
  }

  private isBeforeLast(time: number): boolean {
    const last = this.candles.at(-1)
    return last !== undefined && time < last.time
  }

  private upsert(candle: Candle): CandleChange {
    const candles = this.candles
    for (let i = candles.length - 1; i >= 0; i--) {
      const current = candles[i]!
      if (current.time === candle.time) {
        candles[i] = candle
        return { type: i === candles.length - 1 ? 'last' : 'historical', candle }
      }
      if (current.time < candle.time) {
        candles.splice(i + 1, 0, candle)
        return i === candles.length - 2 ? { type: 'last', candle } : { type: 'reset' }
      }
    }
    candles.unshift(candle)
    return candles.length === 1 ? { type: 'last', candle } : { type: 'reset' }
  }
}
