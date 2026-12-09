package contracts.strategy

import org.springframework.cloud.contract.spec.Contract

// strategy's order executor caps a sell of a strategy's whole position at the available coin (design.md 5.7.2,
// P7-T09).
Contract.make {
    name 'balances'
    description 'The balances of a user, sorted by asset'
    request {
        method GET()
        url '/internal/accounts/user-1/balances'
    }
    response {
        status OK()
        headers {
            contentType(applicationJson())
        }
        body([
                [asset: 'BTC', available: '0.0024937', frozen: '0'],
                [asset: 'USD', available: '975', frozen: '25']])
    }
}
