import Decimal from 'decimal.js'

import type { Portfolio, Position } from '../api/portfolio'

const USD = 'USD'

/**
 * The portfolio revalued at live prices (`ticker:<asset>/USD`), with the same rules as ledger
 * (design.md 5.4.7): value = qty × price (the cost while there is no price), unrealized profit =
 * value − cost, its percentage of the cost to 2 decimals, the share of the total to 4 decimals.
 * Quantities and costs stay the server's; only prices move between refetches.
 */
export function revalue(
  portfolio: Portfolio,
  prices: Record<string, string | undefined>,
): Portfolio {
  const positions = portfolio.positions.map((position) => {
    const live = position.asset === USD ? undefined : prices[position.asset]
    return live === undefined ? position : priced(position, live)
  })
  const equity = positions.reduce((sum, p) => sum.plus(p.value), new Decimal(0))
  const unrealized = positions.reduce(
    (sum, p) => (p.unrealizedPnl === null ? sum : sum.plus(p.unrealizedPnl)),
    new Decimal(0),
  )
  return {
    ...portfolio,
    equity: equity.toString(),
    unrealizedPnl: unrealized.toString(),
    positions: positions.map((p) => ({ ...p, share: share(p.value, equity) })),
  }
}

function priced(position: Position, price: string): Position {
  const value = new Decimal(position.qty).times(price)
  const pnl = value.minus(position.cost)
  const cost = new Decimal(position.cost)
  return {
    ...position,
    price,
    value: value.toString(),
    unrealizedPnl: pnl.toString(),
    unrealizedPnlPercent: cost.isZero()
      ? null
      : pnl.times(100).div(cost).toDecimalPlaces(2, Decimal.ROUND_HALF_EVEN).toFixed(2),
  }
}

function share(value: string, equity: Decimal): string {
  if (equity.isZero()) return '0'
  return new Decimal(value).div(equity).toDecimalPlaces(4, Decimal.ROUND_HALF_EVEN).toFixed(4)
}

/** One slice of the allocation chart. */
export interface Slice {
  asset: string
  value: string
  share: string
}

/**
 * The allocation chart's slices: holdings with a value, largest first; beyond `max` slices the
 * smallest are merged into one `other` slice (its `asset` is empty).
 */
export function allocation(
  portfolio: Portfolio,
  max = 6,
): { slices: Slice[]; other: Slice | null } {
  const held = portfolio.positions
    .filter((p) => new Decimal(p.value).gt(0))
    .sort((a, b) => new Decimal(b.value).comparedTo(a.value))
  if (held.length <= max) {
    return { slices: held.map(({ asset, value, share }) => ({ asset, value, share })), other: null }
  }
  const kept = held.slice(0, max - 1)
  const rest = held.slice(max - 1)
  const sum = (items: Position[], field: 'value' | 'share') =>
    items.reduce((total, p) => total.plus(p[field]), new Decimal(0)).toString()
  return {
    slices: kept.map(({ asset, value, share }) => ({ asset, value, share })),
    other: { asset: '', value: sum(rest, 'value'), share: sum(rest, 'share') },
  }
}
