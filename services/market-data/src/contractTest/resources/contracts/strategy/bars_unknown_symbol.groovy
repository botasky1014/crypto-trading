package contracts.strategy

import org.springframework.cloud.contract.spec.Contract

// A pair market-data does not know (e.g. delisted): strategy gives up the catch-up and waits for live bars.
Contract.make {
    name 'bars_unknown_symbol'
    description 'Unknown pair: 404 SYMBOL_NOT_FOUND'
    request {
        method GET()
        urlPath('/internal/market/DOGE-USD/bars') {
            queryParameters {
                parameter 'tf': '5m'
                parameter 'limit': '1500'
            }
        }
    }
    response {
        status NOT_FOUND()
        headers {
            contentType('application/problem+json')
        }
        body(status: 404, code: 'SYMBOL_NOT_FOUND')
    }
}
