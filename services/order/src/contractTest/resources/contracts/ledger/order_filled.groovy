import org.springframework.cloud.contract.spec.Contract

Contract.make {
    description "A market sell filled in full: ledger settles the fill and releases what is left of the freeze."
    label "order_filled"
    input {
        triggeredBy("orderFilled()")
    }
    outputMessage {
        sentTo("order.events")
        headers {
            header("key", "user-1")
        }
        body([
                eventId      : $(consumer("3f1c2b4a-5d6e-4f70-8a9b-0c1d2e3f4a52"), producer(regex(uuid()))),
                eventType    : "OrderFilled",
                occurredAt   : "2026-12-08T10:00:01Z",
                producer     : "order",
                orderId      : 1002,
                clientOrderId: "ct-1002",
                userId       : "user-1",
                symbol       : "BTC/USD",
                side         : "SELL",
                type         : "MARKET",
                tif          : "IOC",
                source       : "MANUAL",
                status       : "FILLED",
                qty          : "0.002",
                alpacaOrderId: "0b1f3a52-7c3e-4f0d-9a51-0f1b2c3d4e52",
                filledQty    : "0.002",
                avgFillPrice : "45010",
                fillQty      : "0.002",
                fillPrice    : "45010"
        ])
    }
}
