/** Bar lengths of the trade page (design.md 7.1 `tf`), shortest first. */
export const TIMEFRAMES = ['1m', '5m', '15m', '1h', '1d'] as const

export type Timeframe = (typeof TIMEFRAMES)[number]

export const TIMEFRAME_SECONDS: Record<Timeframe, number> = {
  '1m': 60,
  '5m': 300,
  '15m': 900,
  '1h': 3600,
  '1d': 86_400,
}

export function isTimeframe(value: unknown): value is Timeframe {
  return typeof value === 'string' && (TIMEFRAMES as readonly string[]).includes(value)
}

/** `BTC-USD` (path) -> `BTC/USD` (Alpaca format, push channels). */
export function fromPathSymbol(pathSymbol: string): string {
  return pathSymbol.replace('-', '/')
}

/**
 * The push channel with live bars for a timeframe. Daily bars are not pushed (design.md 7.3):
 * the day's candle is built from the minute bars.
 */
export function barsChannel(symbol: string, timeframe: Timeframe): string {
  return `bars:${symbol}:${timeframe === '1d' ? '1m' : timeframe}`
}
