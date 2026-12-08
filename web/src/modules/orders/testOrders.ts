import type { Order } from './api/orders'

/** An order as `order` returns it, for tests. */
export function sampleOrder(changes: Partial<Order> = {}): Order {
  return {
    orderId: 1,
    clientOrderId: 'ct-1',
    symbol: 'BTC/USD',
    side: 'BUY',
    type: 'LIMIT',
    tif: 'GTC',
    source: 'MANUAL',
    qty: '0.001000000000000000',
    notional: null,
    limitPrice: '42000.000000000000000000',
    status: 'ACCEPTED',
    filledQty: '0.000000000000000000',
    avgFillPrice: null,
    rejectReason: null,
    createdAt: '2026-12-08T10:00:00Z',
    ...changes,
  }
}
