package contracts.account

import org.springframework.cloud.contract.spec.Contract

// While anything is frozen (the reset's sells not settled yet) ledger refuses; account tries again later.
Contract.make {
    name 'reset_not_ready'
    description 'Frozen balances: 409 RESET_NOT_READY'
    request {
        method POST()
        url '/internal/accounts/user-frozen/reset'
        headers {
            contentType(applicationJson())
        }
        body(resetId: '8')
    }
    response {
        status CONFLICT()
        headers {
            contentType('application/problem+json')
        }
        body(status: 409, code: 'RESET_NOT_READY')
    }
}
