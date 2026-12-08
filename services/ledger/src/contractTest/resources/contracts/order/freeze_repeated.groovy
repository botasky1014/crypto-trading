package contracts.order

import org.springframework.cloud.contract.spec.Contract

// A repeated freeze request (order's retry after a lost answer) is not an error: 200, nothing changed.
Contract.make {
    name 'freeze_repeated'
    description 'The same freeze again: 200 with created = false'
    request {
        method POST()
        url '/internal/freezes'
        headers {
            contentType(applicationJson())
        }
        body(orderId: 1002, userId: 'user-1', asset: 'USD', amount: '42.105')
    }
    response {
        status OK()
        headers {
            contentType(applicationJson())
        }
        body(orderId: 1002, userId: 'user-1', asset: 'USD', amount: '42.105', created: false)
    }
}
