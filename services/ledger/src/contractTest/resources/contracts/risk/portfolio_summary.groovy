package contracts.risk

import org.springframework.cloud.contract.spec.Contract

// risk R06 / R07 read the portfolio summary when the Redis cache pf:summary:{userId} is missing (P7-T02).
Contract.make {
    name 'portfolio_summary'
    description 'Initial funds, equity, realized profit of the day and value per asset'
    request {
        method GET()
        url '/internal/portfolio/user-trader/summary'
    }
    response {
        status OK()
        headers {
            contentType(applicationJson())
        }
        body([
                userId          : 'user-trader',
                initialFunds    : '1000',
                equity          : '950.5',
                realizedPnlToday: '-120.25',
                day             : '2026-12-09',
                asOf            : '2026-12-09T08:00:00Z',
                assetValues     : [BTC: '700.5', USD: '250']])
    }
}
