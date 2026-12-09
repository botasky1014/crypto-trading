package contracts.account

import org.springframework.cloud.contract.spec.Contract

// A reset's market sell (design.md 5.1.2, P6-T07): 202 with the order as it is now. account repeats the request with
// the same idempotency key to see the order again, until it is finished.
Contract.make {
    name 'reset_sell'
    description 'A market IOC sell of a reset: 202 with the order'
    request {
        method POST()
        url '/internal/orders'
        headers {
            contentType(applicationJson())
        }
        body(
                userId: 'user-1',
                idempotencyKey: '5b0d3c8e-2f4a-3b6c-9d1e-7a8b9c0d1e2f',
                source: 'RESET',
                symbol: 'BTC/USD',
                side: 'SELL',
                type: 'MARKET',
                tif: 'IOC',
                qty: '0.5')
    }
    response {
        status ACCEPTED()
        headers {
            contentType(applicationJson())
        }
        body(
                orderId: 2001,
                status: 'FILLED',
                finished: true,
                qty: '0.5',
                filledQty: '0.5',
                rejectReason: null)
    }
}
