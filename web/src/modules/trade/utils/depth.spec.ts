import { describe, expect, it } from 'vitest'

import { depth, depthSeries } from './depth'

describe('depth', () => {
  const book = depth(
    [
      ['100', '0.1'],
      ['99.5', '0.2'],
      ['99', '0.000000001'],
    ],
    [
      ['101', '1'],
      ['102', '0.5'],
    ],
  )

  it('adds up each side exactly from the best price outwards', () => {
    expect(book.bids.map((level) => level.total)).toEqual(['0.1', '0.3', '0.300000001'])
    expect(book.asks.map((level) => level.total)).toEqual(['1', '1.5'])
    expect(book.maxTotal).toBe('1.5')
  })

  it('draws the chart from the same totals', () => {
    expect(depthSeries(book)).toEqual({
      bids: [
        [99, 0.300000001],
        [99.5, 0.3],
        [100, 0.1],
      ],
      asks: [
        [101, 1],
        [102, 1.5],
      ],
    })
  })

  it('handles an empty book', () => {
    expect(depth([], [])).toEqual({ bids: [], asks: [], maxTotal: '0' })
  })
})
