package contracts.strategy

import org.springframework.cloud.contract.spec.Contract

// strategy reads the bars of an instance it took over, from the start of the last bar in its snapshot (P7-T05).
Contract.make {
    name 'bars_since'
    description 'Bars from a start time, oldest first; unknown vwap and trade count are null'
    request {
        method GET()
        urlPath('/internal/market/BTC-USD/bars') {
            queryParameters {
                parameter 'tf': '5m'
                parameter 'from': '2026-12-09T08:00:00Z'
                parameter 'limit': '1500'
            }
        }
    }
    response {
        status OK()
        headers {
            contentType(applicationJson())
        }
        body([
                [time  : '2026-12-09T08:00:00Z', open: '90000.5', high: '90100', low: '89950', close: '90050.25',
                 volume: '1.25', vwap: '90020.1', tradeCount: 42],
                [time  : '2026-12-09T08:05:00Z', open: '90050.25', high: '90080', low: '90000', close: '90010',
                 volume: '0.5', vwap: null, tradeCount: null]])
    }
}
