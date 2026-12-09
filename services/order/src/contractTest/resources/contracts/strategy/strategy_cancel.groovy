package contracts.strategy

import org.springframework.cloud.contract.spec.Contract

// The cancel of a paused grid's resting order (design.md 5.7.2, P7-T08): answers the order as it is now; strategy
// calls again until the order is final.
Contract.make {
    name 'strategy_cancel'
    description 'Cancel of an accepted limit order: the order is CANCEL_REQUESTED'
    request {
        method POST()
        url '/internal/users/user-1/orders/3002/cancel'
    }
    response {
        status OK()
        headers {
            contentType(applicationJson())
        }
        body(
                orderId: 3002,
                status: 'CANCEL_REQUESTED',
                finished: false,
                qty: '0.0005',
                filledQty: '0',
                rejectReason: null)
    }
}
