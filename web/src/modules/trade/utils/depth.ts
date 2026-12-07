import Decimal from 'decimal.js'

/** One price level with the running total from the best price outwards. */
export interface DepthLevel {
  price: string
  size: string
  total: string
}

export interface Depth {
  /** Best (highest) bid first. */
  bids: DepthLevel[]
  /** Best (lowest) ask first. */
  asks: DepthLevel[]
  /** Largest total of both sides (scales the depth bars). */
  maxTotal: string
}

/** Running totals of both sides; the order book table and the depth chart both use this. */
export function depth(bids: [string, string][], asks: [string, string][]): Depth {
  const side = (levels: [string, string][]): DepthLevel[] => {
    let total = new Decimal(0)
    return levels.map(([price, size]) => {
      total = total.plus(size)
      return { price, size, total: total.toString() }
    })
  }
  const bidLevels = side(bids)
  const askLevels = side(asks)
  const maxTotal = Decimal.max(
    bidLevels.at(-1)?.total ?? 0,
    askLevels.at(-1)?.total ?? 0,
  ).toString()
  return { bids: bidLevels, asks: askLevels, maxTotal }
}

/**
 * Points of the depth chart, [price, total], drawn from left to right: bids from the lowest price
 * to the best bid, then asks from the best ask outwards. Totals are the order book's.
 */
export function depthSeries(depth: Depth): { bids: [number, number][]; asks: [number, number][] } {
  return {
    bids: depth.bids
      .map((level): [number, number] => [Number(level.price), Number(level.total)])
      .reverse(),
    asks: depth.asks.map((level): [number, number] => [Number(level.price), Number(level.total)]),
  }
}
