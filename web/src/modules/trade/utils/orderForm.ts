import Decimal from 'decimal.js'

import type { Asset } from '@/modules/market/types'
import type { PlaceOrderRequest } from '@/modules/orders/api/orders'

/**
 * The order panel's checks and estimates (P5-T09). They repeat the server's rules so most mistakes
 * are caught before a request; the server stays the judge (risk R01-R07, R08, ledger's freeze).
 *
 * - R02: quantity and limit price are positive multiples of the pair's increments; the quantity
 *   (estimated from the amount for a market buy by amount) is at least `minOrderSize`; a buy is
 *   worth at least `minOrderNotional` (10 USD when the pair has none).
 * - R03: an order is worth at most 200,000 USD.
 * - Funds: a buy needs the freeze of design.md 5.4.3 in USD, a sell its quantity in the base asset.
 * - R04 (limit price within a band around the last price) is a server setting and is left to risk.
 *
 * The fee rate, slippage buffer and the limits are the server's defaults; the fee is an estimate
 * (decided 2026-12-08: a frontend constant, Alpaca's taker rate).
 */

/** Estimated fee rate: Alpaca's taker rate (design.md 5.4.5, ledger.fee.estimated-rate). */
export const FEE_RATE = new Decimal('0.0025')
/** order.freeze.max-fee-rate and order.freeze.slippage-buffer (design.md 5.4.3). */
const FREEZE_FEE_RATE = new Decimal('0.0025')
const SLIPPAGE_BUFFER = new Decimal('0.01')
/** R03: Alpaca's largest order (risk.max-order-notional). */
export const MAX_ORDER_NOTIONAL = new Decimal('200000')
/** R02: smallest buy for pairs without `minOrderNotional` (risk.min-buy-notional). */
export const MIN_BUY_NOTIONAL = new Decimal('10')
/** USD amounts have cents. */
export const USD_DIGITS = 2

export type Side = 'BUY' | 'SELL'
export type OrderType = 'MARKET' | 'LIMIT'
export type TimeInForce = 'GTC' | 'IOC'
/** A market buy can be by quantity or by amount (USD); everything else is by quantity. */
export type SizeMode = 'QTY' | 'NOTIONAL'

export interface OrderDraft {
  side: Side
  type: OrderType
  tif: TimeInForce
  mode: SizeMode
  qty: string
  notional: string
  limitPrice: string
}

export interface OrderContext {
  asset: Asset
  /** Best ask for a buy, best bid for a sell, else the last price; null when unknown. */
  referencePrice: string | null
  /** Available USD and base asset; null while unknown. */
  quoteAvailable: string | null
  baseAvailable: string | null
}

export type Field = 'qty' | 'notional' | 'limitPrice' | 'form'

/** An error: a locale key under `trade.orderForm.errors` and its parameters. */
export interface FieldError {
  key: string
  params?: Record<string, string>
}

export interface Estimate {
  /** Quantity of the base asset (estimated for a market buy by amount). */
  qty: Decimal | null
  /** Order value in USD. */
  amount: Decimal | null
  /** Estimated fee and the asset it is taken from (the asset received, design.md 5.4.5). */
  fee: Decimal | null
  feeAsset: string
}

export interface Checked {
  errors: Partial<Record<Field, FieldError>>
  estimate: Estimate
  /** The request to send, or null while there are errors. */
  request: PlaceOrderRequest | null
}

export function baseAsset(symbol: string): string {
  return symbol.split('/')[0] ?? symbol
}

export function quoteAsset(symbol: string): string {
  return symbol.split('/')[1] ?? 'USD'
}

function parse(value: string): Decimal | null {
  const text = value.trim()
  if (!/^\d*\.?\d+$|^\d+\.$/.test(text)) return null
  return new Decimal(text)
}

/**
 * Truncates to a multiple of the increment, without trailing zeros ("0.0012345", "0.0001" ->
 * "0.0012"); keeps what is not a number.
 */
export function roundDownTo(value: string, increment: string): string {
  const parsed = parse(value)
  if (parsed === null) return value
  const step = new Decimal(increment)
  return parsed.div(step).floor().mul(step).toFixed()
}

function isMultiple(value: Decimal, increment: string): boolean {
  return value.mod(new Decimal(increment)).isZero()
}

/** Whether the draft is a market buy by amount (the only order sent with `notional`). */
export function byNotional(draft: OrderDraft): boolean {
  return draft.type === 'MARKET' && draft.side === 'BUY' && draft.mode === 'NOTIONAL'
}

export function checkOrder(draft: OrderDraft, context: OrderContext): Checked {
  const { asset } = context
  const errors: Partial<Record<Field, FieldError>> = {}
  const base = baseAsset(asset.symbol)
  const quote = quoteAsset(asset.symbol)
  const notionalOrder = byNotional(draft)

  let qty: Decimal | null = null
  let notional: Decimal | null = null
  let limitPrice: Decimal | null = null

  if (notionalOrder) {
    notional = parse(draft.notional)
    if (draft.notional.trim() === '') errors.notional = { key: 'notionalRequired' }
    else if (notional === null || notional.isZero()) errors.notional = { key: 'positive' }
    else if (notional.decimalPlaces() > USD_DIGITS)
      errors.notional = { key: 'notionalDigits', params: { digits: String(USD_DIGITS) } }
  } else {
    qty = parse(draft.qty)
    if (draft.qty.trim() === '') errors.qty = { key: 'qtyRequired' }
    else if (qty === null || qty.isZero()) errors.qty = { key: 'positive' }
    else if (!isMultiple(qty, asset.qtyIncrement))
      errors.qty = { key: 'qtyIncrement', params: { increment: asset.qtyIncrement } }
  }

  if (draft.type === 'LIMIT') {
    limitPrice = parse(draft.limitPrice)
    if (draft.limitPrice.trim() === '') errors.limitPrice = { key: 'priceRequired' }
    else if (limitPrice === null || limitPrice.isZero()) errors.limitPrice = { key: 'positive' }
    else if (!isMultiple(limitPrice, asset.priceIncrement))
      errors.limitPrice = { key: 'priceIncrement', params: { increment: asset.priceIncrement } }
  }

  const reference = context.referencePrice === null ? null : new Decimal(context.referencePrice)
  const valuation = draft.type === 'LIMIT' ? limitPrice : reference
  const usable = (value: Decimal | null) => (value !== null && value.gt(0) ? value : null)
  const price = usable(valuation)

  const estimatedQty = notionalOrder
    ? notional && price
      ? notional.div(price)
      : null
    : usable(qty)
  const amount = notionalOrder
    ? usable(notional)
    : estimatedQty && price
      ? estimatedQty.mul(price)
      : null
  const fee =
    draft.side === 'BUY'
      ? estimatedQty
        ? estimatedQty.mul(FEE_RATE)
        : null
      : amount
        ? amount.mul(FEE_RATE)
        : null

  if (draft.type === 'MARKET' && reference === null && !errors.qty && !errors.notional) {
    errors.form = { key: 'noReferencePrice' }
  }
  if (!errors.qty && !errors.notional && estimatedQty && estimatedQty.lt(asset.minOrderSize)) {
    errors[notionalOrder ? 'notional' : 'qty'] = {
      key: 'minQty',
      params: { min: asset.minOrderSize, asset: base },
    }
  }
  const minBuy = new Decimal(asset.minOrderNotional || 0).gt(0)
    ? new Decimal(asset.minOrderNotional)
    : MIN_BUY_NOTIONAL
  const fieldErrors = Object.keys(errors).length > 0
  if (!errors.form && !fieldErrors && amount) {
    if (draft.side === 'BUY' && amount.lt(minBuy)) {
      errors.form = { key: 'minNotional', params: { min: minBuy.toString() } }
    } else if (amount.gt(MAX_ORDER_NOTIONAL)) {
      errors.form = { key: 'maxNotional', params: { max: MAX_ORDER_NOTIONAL.toString() } }
    }
  }
  if (!errors.form && Object.keys(errors).length === 0) {
    const needed = freeze(draft, qty, notional, limitPrice, reference)
    const available = draft.side === 'BUY' ? context.quoteAvailable : context.baseAvailable
    if (needed && available !== null && needed.gt(available)) {
      errors.form = {
        key: 'insufficient',
        params: { asset: draft.side === 'BUY' ? quote : base },
      }
    }
  }

  const estimate: Estimate = {
    qty: estimatedQty,
    amount,
    fee,
    feeAsset: draft.side === 'BUY' ? base : quote,
  }
  const valid = Object.keys(errors).length === 0
  return {
    errors,
    estimate,
    request: valid
      ? {
          symbol: asset.symbol,
          side: draft.side,
          type: draft.type,
          tif: draft.tif,
          qty: notionalOrder ? null : draft.qty.trim(),
          notional: notionalOrder ? draft.notional.trim() : null,
          limitPrice: draft.type === 'LIMIT' ? draft.limitPrice.trim() : null,
        }
      : null,
  }
}

/** What ledger freezes for the order (design.md 5.4.3); null when it cannot be computed. */
function freeze(
  draft: OrderDraft,
  qty: Decimal | null,
  notional: Decimal | null,
  limitPrice: Decimal | null,
  reference: Decimal | null,
): Decimal | null {
  if (draft.side === 'SELL') return qty
  const fee = FREEZE_FEE_RATE.plus(1)
  if (draft.type === 'LIMIT') return qty && limitPrice ? qty.mul(limitPrice).mul(fee) : null
  if (notional) return notional.mul(fee)
  return qty && reference ? qty.mul(reference).mul(SLIPPAGE_BUFFER.plus(1)).mul(fee) : null
}
