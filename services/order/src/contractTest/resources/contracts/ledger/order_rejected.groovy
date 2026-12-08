import org.springframework.cloud.contract.spec.Contract

Contract.make {
    description "Alpaca refused the order: a final state without fills, ledger releases the whole freeze."
    label "order_rejected"
    input {
        triggeredBy("orderRejected()")
    }
    outputMessage {
        sentTo("order.events")
        headers {
            header("key", "user-1")
        }
        body([
                eventId      : $(consumer("3f1c2b4a-5d6e-4f70-8a9b-0c1d2e3f4a54"), producer(regex(uuid()))),
                eventType    : "OrderRejected",
                occurredAt   : "2026-12-08T10:00:01Z",
                producer     : "order",
                orderId      : 1004,
                clientOrderId: "ct-1004",
                userId       : "user-1",
                symbol       : "BTC/USD",
                side         : "BUY",
                type         : "LIMIT",
                tif          : "GTC",
                source       : "MANUAL",
                status       : "REJECTED",
                qty          : "0.001",
                limitPrice   : "45000",
                filledQty    : "0",
                rejectReason : "ALPACA_403"
        ])
    }
}
