package contracts.account

import org.springframework.cloud.contract.spec.Contract

// account opens the user's account on the first GET /api/me (design.md 5.1.1): 200 with the funding status.
Contract.make {
    name 'provision_funded'
    description 'Opening an account with the opening USD: FUNDED, newly funded, the balances'
    request {
        method POST()
        url '/internal/accounts/user-funded/provision'
    }
    response {
        status OK()
        headers {
            contentType(applicationJson())
        }
        body(
                userId: 'user-funded',
                fundingStatus: 'FUNDED',
                newlyFunded: true,
                balances: [[asset: 'USD', available: '1000', frozen: '0']])
    }
}
