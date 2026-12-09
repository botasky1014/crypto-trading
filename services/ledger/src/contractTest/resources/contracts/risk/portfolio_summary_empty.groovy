package contracts.risk

import org.springframework.cloud.contract.spec.Contract

// A user without holdings (never traded, or no account): zeros, not 404.
Contract.make {
    name 'portfolio_summary_empty'
    description 'A user without holdings gets zeros'
    request {
        method GET()
        url '/internal/portfolio/user-new/summary'
    }
    response {
        status OK()
        headers {
            contentType(applicationJson())
        }
        body([
                userId          : 'user-new',
                initialFunds    : '0',
                equity          : '0',
                realizedPnlToday: '0',
                day             : '2026-12-09',
                asOf            : '2026-12-09T08:00:00Z',
                assetValues     : [:]])
    }
}
