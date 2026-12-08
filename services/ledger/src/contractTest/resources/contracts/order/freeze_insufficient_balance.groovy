package contracts.order

import org.springframework.cloud.contract.spec.Contract

// A shortage is a Problem Details 409 with code INSUFFICIENT_BALANCE; order stores the code as the reject reason.
Contract.make {
    name 'freeze_insufficient_balance'
    description 'Not enough available balance: 409 INSUFFICIENT_BALANCE'
    request {
        method POST()
        url '/internal/freezes'
        headers {
            contentType(applicationJson())
        }
        body(orderId: 1003, userId: 'user-1', asset: 'USD', amount: '1000000')
    }
    response {
        status CONFLICT()
        headers {
            contentType('application/problem+json')
        }
        body(status: 409, code: 'INSUFFICIENT_BALANCE')
    }
}
