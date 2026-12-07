import { describe, expect, it } from 'vitest'

import {
  decimalPlaces,
  direction,
  formatDecimal,
  formatPercentChange,
  priceDigits,
} from './decimal'

describe('decimal', () => {
  it('reads the decimal places of an increment', () => {
    expect(decimalPlaces('0.01')).toBe(2)
    expect(decimalPlaces('1E-9')).toBe(9)
    expect(decimalPlaces('1')).toBe(0)
  })

  it('picks fraction digits by price size, capped by the increment', () => {
    expect(priceDigits('97123.5', '0.000000001')).toBe(2)
    expect(priceDigits('0.3812', '0.000000001')).toBe(4)
    expect(priceDigits('0.00001234', '0.000000001')).toBe(8)
    expect(priceDigits('97123.5', '1')).toBe(0)
  })

  it('truncates instead of rounding and keeps every digit of large values', () => {
    expect(formatDecimal('97123.459', 2, 'en-US')).toBe('97,123.45')
    expect(formatDecimal('97123.5', 2, 'en-US')).toBe('97,123.50')
    expect(formatDecimal('12345678901234567.891', 2, 'en-US')).toBe('12,345,678,901,234,567.89')
    expect(formatDecimal('-1.239', 2, 'en-US')).toBe('-1.23')
  })

  it('formats with the UI language', () => {
    expect(formatDecimal('97123.5', 2, 'zh-CN')).toBe('97,123.50')
    expect(formatDecimal('97123.5', 2, 'de-DE')).toBe('97.123,50')
  })

  it('shows a change in percent with its sign', () => {
    expect(formatPercentChange('1.2345', 'en-US')).toBe('+1.23%')
    expect(formatPercentChange('-0.4065', 'en-US')).toBe('-0.40%')
    expect(formatPercentChange('0.0000', 'en-US')).toBe('0.00%')
  })

  it('tells the direction', () => {
    expect(direction('0.5')).toBe('up')
    expect(direction('-0.0001')).toBe('down')
    expect(direction('0')).toBe('flat')
    expect(direction(null)).toBe('flat')
  })
})
