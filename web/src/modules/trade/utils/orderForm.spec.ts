import { describe, expect, it } from 'vitest'

import type { Asset } from '@/modules/market/types'

import { checkOrder, type OrderContext, type OrderDraft, roundDownTo } from './orderForm'

const BTC: Asset = {
  symbol: 'BTC/USD',
  status: 'ACTIVE',
  minOrderSize: '0.0001',
  qtyIncrement: '0.000001',
  priceIncrement: '0.01',
  minOrderNotional: '10',
  updatedAt: '2026-12-08T00:00:00Z',
}

function draft(changes: Partial<OrderDraft> = {}): OrderDraft {
  return {
    side: 'BUY',
    type: 'LIMIT',
    tif: 'GTC',
    mode: 'QTY',
    qty: '0.001',
    notional: '',
    limitPrice: '97000',
    ...changes,
  }
}

function context(changes: Partial<OrderContext> = {}): OrderContext {
  return {
    asset: BTC,
    referencePrice: '97000',
    quoteAvailable: '1000',
    baseAvailable: '0.5',
    ...changes,
  }
}

const errorKeys = (d: OrderDraft, c: OrderContext = context()) =>
  Object.fromEntries(Object.entries(checkOrder(d, c).errors).map(([field, e]) => [field, e.key]))

describe('checkOrder', () => {
  it('builds the request of a valid limit buy with the estimates', () => {
    const checked = checkOrder(draft(), context())

    expect(checked.errors).toEqual({})
    expect(checked.request).toEqual({
      symbol: 'BTC/USD',
      side: 'BUY',
      type: 'LIMIT',
      tif: 'GTC',
      qty: '0.001',
      notional: null,
      limitPrice: '97000',
    })
    expect(checked.estimate.amount?.toString()).toBe('97')
    // A buy pays the fee in the asset it receives (design.md 5.4.5).
    expect(checked.estimate.fee?.toString()).toBe('0.0000025')
    expect(checked.estimate.feeAsset).toBe('BTC')
  })

  it('values a sell at the reference price and takes the fee in USD', () => {
    const checked = checkOrder(
      draft({ side: 'SELL', type: 'MARKET', limitPrice: '' }),
      context({ referencePrice: '96000' }),
    )

    expect(checked.request?.limitPrice).toBeNull()
    expect(checked.estimate.amount?.toString()).toBe('96')
    expect(checked.estimate.fee?.toString()).toBe('0.24')
    expect(checked.estimate.feeAsset).toBe('USD')
  })

  it('sends a market buy by amount with notional only and estimates the quantity', () => {
    const checked = checkOrder(
      draft({ type: 'MARKET', mode: 'NOTIONAL', notional: '50', qty: '' }),
      context({ referencePrice: '100000' }),
    )

    expect(checked.request).toMatchObject({ qty: null, notional: '50', limitPrice: null })
    expect(checked.estimate.qty?.toString()).toBe('0.0005')
  })

  it('checks the precision of R02', () => {
    expect(errorKeys(draft({ qty: '0.0000015' }))).toEqual({ qty: 'qtyIncrement' })
    expect(errorKeys(draft({ limitPrice: '97000.001' }))).toEqual({ limitPrice: 'priceIncrement' })
    expect(errorKeys(draft({ qty: '', limitPrice: '' }))).toEqual({
      qty: 'qtyRequired',
      limitPrice: 'priceRequired',
    })
    expect(errorKeys(draft({ qty: '0', limitPrice: 'abc' }))).toEqual({
      qty: 'positive',
      limitPrice: 'positive',
    })
    expect(
      errorKeys(draft({ type: 'MARKET', mode: 'NOTIONAL', notional: '12.345', qty: '' })),
    ).toEqual({ notional: 'notionalDigits' })
  })

  it('checks the minimum size and the minimum buy of R02', () => {
    expect(errorKeys(draft({ qty: '0.00005' }))).toEqual({ qty: 'minQty' })
    // 0.0001 BTC at 97,000 is 9.70 USD: below the 10 USD of a buy.
    expect(errorKeys(draft({ qty: '0.0001' }))).toEqual({ form: 'minNotional' })
    // A sell has no minimum amount.
    expect(errorKeys(draft({ side: 'SELL', qty: '0.0001' }))).toEqual({})
  })

  it('takes 10 USD as the minimum buy when the pair has none', () => {
    const asset = { ...BTC, minOrderNotional: '0' }
    expect(errorKeys(draft({ qty: '0.0001' }), context({ asset }))).toEqual({
      form: 'minNotional',
    })
  })

  it('checks the maximum of R03', () => {
    expect(
      errorKeys(draft({ qty: '3', limitPrice: '97000' }), context({ quoteAvailable: '1000000' })),
    ).toEqual({ form: 'maxNotional' })
  })

  it('compares the freeze with the available funds', () => {
    // 0.01 x 97,000 x 1.0025 = 972.43 USD.
    expect(errorKeys(draft({ qty: '0.01' }), context({ quoteAvailable: '972.42' }))).toEqual({
      form: 'insufficient',
    })
    expect(errorKeys(draft({ qty: '0.01' }), context({ quoteAvailable: '972.425' }))).toEqual({})
    // A market buy by quantity adds the 1 % slippage buffer.
    expect(
      errorKeys(
        draft({ type: 'MARKET', qty: '0.01', limitPrice: '' }),
        context({ quoteAvailable: '980' }),
      ),
    ).toEqual({ form: 'insufficient' })
    expect(errorKeys(draft({ side: 'SELL', qty: '0.6' }))).toEqual({ form: 'insufficient' })
  })

  it('needs a reference price for a market order', () => {
    expect(
      errorKeys(draft({ type: 'MARKET', limitPrice: '' }), context({ referencePrice: null })),
    ).toEqual({ form: 'noReferencePrice' })
  })
})

describe('roundDownTo', () => {
  it('truncates to the increment and keeps what is not a number', () => {
    expect(roundDownTo('0.0012345', '0.000001')).toBe('0.001234')
    expect(roundDownTo('97000.129', '0.01')).toBe('97000.12')
    expect(roundDownTo('12.50', '0.01')).toBe('12.5')
    expect(roundDownTo('45093.49', '0.000000001')).toBe('45093.49')
    expect(roundDownTo('abc', '0.01')).toBe('abc')
  })
})
