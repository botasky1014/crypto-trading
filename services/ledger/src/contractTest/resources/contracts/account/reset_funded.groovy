package contracts.account

import org.springframework.cloud.contract.spec.Contract

// The ledger part of a reset (design.md 5.1.2, P6-T07): 200 with the funding status and the new balances.
Contract.make {
    name 'reset_funded'
    description 'Resetting an account: dust and USD to PLATFORM, the opening USD again'
    request {
        method POST()
        url '/internal/accounts/user-funded/reset'
        headers {
            contentType(applicationJson())
        }
        body(resetId: '7')
    }
    response {
        status OK()
        headers {
            contentType(applicationJson())
        }
        body(
                userId: 'user-funded',
                fundingStatus: 'FUNDED',
                balances: [[asset: 'BTC', available: '0', frozen: '0'], [asset: 'USD', available: '1000', frozen: '0']])
    }
}
