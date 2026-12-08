import org.springframework.cloud.contract.spec.Contract

Contract.make {
    description "Alpaca accepted the order: no balance changes, ledger skips it."
    label "order_accepted"
    input {
        triggeredBy("orderAccepted()")
    }
    outputMessage {
        sentTo("order.events")
        headers {
            header("key", "user-1")
        }
        body([
                eventId      : $(consumer("3f1c2b4a-5d6e-4f70-8a9b-0c1d2e3f4a55"), producer(regex(uuid()))),
                eventType    : "OrderAccepted",
                occurredAt   : "2026-12-08T10:00:01Z",
                producer     : "order",
                orderId      : 1005,
                clientOrderId: "ct-1005",
                userId       : "user-1",
                symbol       : "BTC/USD",
                side         : "BUY",
                type         : "LIMIT",
                tif          : "GTC",
                source       : "MANUAL",
                status       : "ACCEPTED",
                qty          : "0.001",
                limitPrice   : "45000",
                alpacaOrderId: "0b1f3a52-7c3e-4f0d-9a51-0f1b2c3d4e55",
                filledQty    : "0"
        ])
    }
}
