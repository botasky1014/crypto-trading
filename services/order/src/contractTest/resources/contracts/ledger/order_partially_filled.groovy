import org.springframework.cloud.contract.spec.Contract

Contract.make {
    description "A buy limit order partially filled: ledger settles this fill (fillQty at fillPrice) and keeps the freeze."
    label "order_partially_filled"
    input {
        triggeredBy("orderPartiallyFilled()")
    }
    outputMessage {
        sentTo("order.events")
        headers {
            header("key", "user-1")
        }
        body([
                eventId      : $(consumer("3f1c2b4a-5d6e-4f70-8a9b-0c1d2e3f4a51"), producer(regex(uuid()))),
                eventType    : "OrderFilled",
                occurredAt   : "2026-12-08T10:00:01Z",
                producer     : "order",
                orderId      : 1001,
                clientOrderId: "ct-1001",
                userId       : "user-1",
                symbol       : "BTC/USD",
                side         : "BUY",
                type         : "LIMIT",
                tif          : "GTC",
                source       : "MANUAL",
                status       : "PARTIALLY_FILLED",
                qty          : "0.001",
                limitPrice   : "45000",
                alpacaOrderId: "0b1f3a52-7c3e-4f0d-9a51-0f1b2c3d4e5f",
                filledQty    : "0.0004",
                avgFillPrice : "44990.5",
                fillQty      : "0.0004",
                fillPrice    : "44990.5"
        ])
    }
}
