package contracts.order

import org.springframework.cloud.contract.spec.Contract

// order's saga freezes the order's amount (design.md 5.3.2, 7.2). order reads any 2xx as frozen.
Contract.make {
    name 'freeze_created'
    description 'A new freeze for an order: 201 with the freeze'
    request {
        method POST()
        url '/internal/freezes'
        headers {
            contentType(applicationJson())
        }
        body(orderId: 1001, userId: 'user-1', asset: 'USD', amount: '42.105')
    }
    response {
        status CREATED()
        headers {
            contentType(applicationJson())
        }
        body(orderId: 1001, userId: 'user-1', asset: 'USD', amount: '42.105', created: true)
    }
}
