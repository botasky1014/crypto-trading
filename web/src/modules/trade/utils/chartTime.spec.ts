import { describe, expect, it } from 'vitest'

import { crosshairLabel, tickLabel } from './chartTime'

const MIDNIGHT_UTC = Date.UTC(2026, 11, 7) / 1000

describe('chart time labels', () => {
  it('shows intraday times in the local time zone', () => {
    const local = new Intl.DateTimeFormat('en-US', {
      hour: '2-digit',
      minute: '2-digit',
      hourCycle: 'h23',
    }).format(new Date(MIDNIGHT_UTC * 1000))

    expect(tickLabel(MIDNIGHT_UTC, 3, 'en-US', false)).toBe(local)
  })

  it('shows the UTC date of a daily candle', () => {
    expect(tickLabel(MIDNIGHT_UTC, 2, 'en-US', true)).toBe('Dec 7')
    expect(crosshairLabel(MIDNIGHT_UTC, 'en-US', true)).toBe('Dec 7, 2026')
  })

  it('follows the UI language', () => {
    const zhMonth = new Intl.DateTimeFormat('zh-CN', { month: 'short', timeZone: 'UTC' }).format(
      new Date(MIDNIGHT_UTC * 1000),
    )
    expect(tickLabel(MIDNIGHT_UTC, 1, 'zh-CN', true)).toBe(zhMonth)
    expect(tickLabel(MIDNIGHT_UTC, 1, 'en-US', true)).toBe('Dec')
    expect(tickLabel(MIDNIGHT_UTC, 0, 'en-US', true)).toBe('2026')
  })
})
