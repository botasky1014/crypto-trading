package contracts.order

import org.springframework.cloud.contract.spec.Contract

// An order without a freeze: 404 FREEZE_NOT_FOUND, which order treats as "nothing frozen".
Contract.make {
    name 'release_without_freeze'
    description 'Releasing an order that has no freeze: 404 FREEZE_NOT_FOUND'
    request {
        method DELETE()
        url '/internal/freezes/2002'
    }
    response {
        status NOT_FOUND()
        headers {
            contentType('application/problem+json')
        }
        body(status: 404, code: 'FREEZE_NOT_FOUND')
    }
}
