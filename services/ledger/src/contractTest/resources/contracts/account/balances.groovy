package contracts.account

import org.springframework.cloud.contract.spec.Contract

// account reads the balances before and during a reset (design.md 5.1.2, P6-T07).
Contract.make {
    name 'balances'
    description 'The balances of a user, sorted by asset'
    request {
        method GET()
        url '/internal/accounts/user-funded/balances'
    }
    response {
        status OK()
        headers {
            contentType(applicationJson())
        }
        body([
                [asset: 'BTC', available: '0.5', frozen: '0'],
                [asset: 'USD', available: '400.5', frozen: '0']])
    }
}
