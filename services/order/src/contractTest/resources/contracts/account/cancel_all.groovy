package contracts.account

import org.springframework.cloud.contract.spec.Contract

// The first step of a reset (design.md 5.1.2, P6-T07): cancel every open order; repeated until none is open.
Contract.make {
    name 'cancel_all'
    description 'Cancel all open orders of a user: how many are still open, how many cancels were requested'
    request {
        method POST()
        url '/internal/users/user-1/cancel-all'
    }
    response {
        status OK()
        headers {
            contentType(applicationJson())
        }
        body(openOrders: 2, cancelRequested: 2)
    }
}
