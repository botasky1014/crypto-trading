package contracts.strategy

import org.springframework.cloud.contract.spec.Contract

// The order of a strategy signal (design.md 5.7.2, P7-T09): the signal id is the idempotency key, so a signal
// delivered again gets the same order. 202 with the order as it is now.
Contract.make {
    name 'strategy_order'
    description 'A market buy by amount for a strategy signal: 202 with the order'
    request {
        method POST()
        url '/internal/orders'
        headers {
            contentType(applicationJson())
        }
        body(
                userId: 'user-1',
                idempotencyKey: '7c1e4d2a-9b3f-3a5c-8d6e-1f2a3b4c5d6e',
                source: 'STRATEGY',
                symbol: 'BTC/USD',
                side: 'BUY',
                type: 'MARKET',
                tif: 'IOC',
                notional: '25')
    }
    response {
        status ACCEPTED()
        headers {
            contentType(applicationJson())
        }
        body(
                orderId: 3001,
                status: 'FUNDS_FROZEN',
                finished: false,
                qty: null,
                filledQty: '0',
                rejectReason: null)
    }
}
