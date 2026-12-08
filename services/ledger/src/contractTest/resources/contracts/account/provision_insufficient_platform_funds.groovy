package contracts.account

import org.springframework.cloud.contract.spec.Contract

// PLATFORM is short of USD: still 200, the user gets balance rows at 0 and account retries later.
Contract.make {
    name 'provision_insufficient_platform_funds'
    description 'Opening an account while PLATFORM is short of USD: 200 INSUFFICIENT_PLATFORM_FUNDS'
    request {
        method POST()
        url '/internal/accounts/user-short/provision'
    }
    response {
        status OK()
        headers {
            contentType(applicationJson())
        }
        body(
                userId: 'user-short',
                fundingStatus: 'INSUFFICIENT_PLATFORM_FUNDS',
                newlyFunded: false,
                balances: [[asset: 'USD', available: '0', frozen: '0']])
    }
}
