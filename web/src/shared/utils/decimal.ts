import Decimal from 'decimal.js'

/**
 * Decimal amounts from the API (plain strings, design.md 7.1): computed with decimal.js, shown with
 * Intl.NumberFormat (design.md 12.3), truncated to the asset's precision, never rounded up.
 */

/** Decimal places of an increment such as "0.01" or "1E-9". */
export function decimalPlaces(increment: string): number {
  return new Decimal(increment).decimalPlaces()
}

/**
 * Fraction digits to show a price with: enough for its size, but never finer than the price
 * increment. Fixed per pair, so the digits do not shift while the price moves.
 */
export function priceDigits(price: string, priceIncrement: string): number {
  const value = new Decimal(price).abs()
  const bySize = value.gte(1) ? 2 : value.gte('0.01') ? 4 : 8
  return Math.min(bySize, decimalPlaces(priceIncrement))
}

/**
 * Intl.NumberFormat formats a decimal string exactly (ECMA-402 NumberFormat v3), without going
 * through a binary float; TypeScript's lib only declares number | bigint.
 */
function formatExact(format: Intl.NumberFormat, decimal: string): string {
  return format.format(decimal as unknown as number)
}

/** Fraction digits to show a quantity with: the quantity increment's, at most 8. */
export function sizeDigits(qtyIncrement: string): number {
  return Math.min(8, decimalPlaces(qtyIncrement))
}

/** Truncates to `digits` and formats with exactly that many fraction digits, e.g. "97,123.50". */
export function formatDecimal(value: string, digits: number, locale: string): string {
  const truncated = new Decimal(value).toDecimalPlaces(digits, Decimal.ROUND_DOWN).toFixed(digits)
  return formatExact(
    new Intl.NumberFormat(locale, { minimumFractionDigits: digits, maximumFractionDigits: digits }),
    truncated,
  )
}

export type Direction = 'up' | 'down' | 'flat'

export function direction(value: string | null | undefined): Direction {
  if (value === null || value === undefined) return 'flat'
  const sign = new Decimal(value).comparedTo(0)
  return sign > 0 ? 'up' : sign < 0 ? 'down' : 'flat'
}

/** A change in percent ("1.2345" = 1.2345 %) as a signed percentage with 2 decimals: "+1.23%". */
export function formatPercentChange(percent: string, locale: string): string {
  const ratio = new Decimal(percent).div(100).toDecimalPlaces(4, Decimal.ROUND_DOWN).toFixed(4)
  return formatExact(
    new Intl.NumberFormat(locale, {
      style: 'percent',
      minimumFractionDigits: 2,
      maximumFractionDigits: 2,
      signDisplay: 'exceptZero',
    }),
    ratio,
  )
}
