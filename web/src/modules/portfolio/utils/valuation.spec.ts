import { describe, expect, it } from 'vitest'

import type { Portfolio, Position } from '../api/portfolio'
import { allocation, revalue } from './valuation'

function position(asset: string, qty: string, cost: string, price: string | null): Position {
  const value = price === null ? cost : (Number(qty) * Number(price)).toString()
  return {
    asset,
    qty,
    avgCost: asset === 'USD' ? '1' : (Number(cost) / Number(qty)).toString(),
    cost,
    price,
    value,
    share: '0',
    unrealizedPnl:
      price === null || asset === 'USD' ? null : (Number(value) - Number(cost)).toString(),
    unrealizedPnlPercent: null,
  }
}

const PORTFOLIO: Portfolio = {
  equity: '1100',
  realizedPnlToday: '-2.5',
  realizedPnlTotal: '4',
  unrealizedPnl: '100',
  asOf: '2026-12-09T10:00:00Z',
  positions: [
    position('USD', '500', '500', '1'),
    position('BTC', '0.01', '500', '60000'),
    position('ETH', '0.1', '300', null),
  ],
}

describe('revalue', () => {
  it('values the holdings at the live prices like ledger does', () => {
    const live = revalue(PORTFOLIO, { BTC: '50000', ETH: '3300' })

    const btc = live.positions.find((p) => p.asset === 'BTC')!
    expect(btc.price).toBe('50000')
    expect(btc.value).toBe('500')
    expect(btc.unrealizedPnl).toBe('0')
    expect(btc.unrealizedPnlPercent).toBe('0.00')
    const eth = live.positions.find((p) => p.asset === 'ETH')!
    expect(eth.value).toBe('330')
    expect(eth.unrealizedPnl).toBe('30')
    expect(eth.unrealizedPnlPercent).toBe('10.00')
    expect(live.equity).toBe('1330')
    expect(live.unrealizedPnl).toBe('30')
    // Shares of the new total, 4 decimals; profit figures that do not move stay the server's.
    expect(live.positions.map((p) => p.share)).toEqual(['0.3759', '0.3759', '0.2481'])
    expect(live.realizedPnlToday).toBe('-2.5')
  })

  it('keeps the server values while an asset has no live price, and never reprices USD', () => {
    const live = revalue(PORTFOLIO, { USD: '2' })

    expect(live.positions.map((p) => p.value)).toEqual(['500', '600', '300'])
    expect(live.equity).toBe('1400')
    expect(live.positions.find((p) => p.asset === 'USD')!.unrealizedPnl).toBeNull()
  })

  it('rounds the profit percentage half-even to 2 decimals', () => {
    const portfolio = { ...PORTFOLIO, positions: [position('BTC', '3', '3', '1')] }

    expect(revalue(portfolio, { BTC: '1.00001' }).positions[0]!.unrealizedPnlPercent).toBe('0.00')
    expect(revalue(portfolio, { BTC: '1.00015' }).positions[0]!.unrealizedPnlPercent).toBe('0.02')
  })
})

describe('allocation', () => {
  it('lists the held assets largest first, without empty ones', () => {
    const live = revalue(
      { ...PORTFOLIO, positions: [...PORTFOLIO.positions, position('SOL', '0', '0', '200')] },
      {},
    )

    expect(allocation(live).slices.map((s) => s.asset)).toEqual(['BTC', 'USD', 'ETH'])
    expect(allocation(live).other).toBeNull()
  })

  it('merges the smallest into one slice beyond the maximum', () => {
    const { slices, other } = allocation(PORTFOLIO, 2)

    expect(slices.map((s) => s.asset)).toEqual(['BTC'])
    expect(other).toEqual({ asset: '', value: '800', share: '0' })
  })
})
