import type { marketData } from '@/shared/api/types'

// Types generated from market-data's OpenAPI document (`pnpm gen:api`).
type Schemas = marketData.components['schemas']

export type Asset = Schemas['AssetResponse']
export type MarketSnapshot = Schemas['MarketSnapshotResponse']
export type Bar = Schemas['BarResponse']

/** `BTC/USD` -> `BTC-USD` (path format, design.md 7.1). */
export function toPathSymbol(symbol: string): string {
  return symbol.replace('/', '-')
}
