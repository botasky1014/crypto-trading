package com.cryptotrading.alpaca.model.trading;

import com.fasterxml.jackson.annotation.JsonEnumDefaultValue;
import com.fasterxml.jackson.annotation.JsonProperty;

/** Order status as reported by Alpaca (Order schema of the Trading API). */
public enum OrderStatus {
    @JsonProperty("new")
    NEW,
    @JsonProperty("partially_filled")
    PARTIALLY_FILLED,
    @JsonProperty("filled")
    FILLED,
    @JsonProperty("done_for_day")
    DONE_FOR_DAY,
    @JsonProperty("canceled")
    CANCELED,
    @JsonProperty("expired")
    EXPIRED,
    @JsonProperty("replaced")
    REPLACED,
    @JsonProperty("pending_cancel")
    PENDING_CANCEL,
    @JsonProperty("pending_replace")
    PENDING_REPLACE,
    @JsonProperty("accepted")
    ACCEPTED,
    @JsonProperty("pending_new")
    PENDING_NEW,
    @JsonProperty("accepted_for_bidding")
    ACCEPTED_FOR_BIDDING,
    @JsonProperty("pending_review")
    PENDING_REVIEW,
    @JsonProperty("stopped")
    STOPPED,
    @JsonProperty("rejected")
    REJECTED,
    @JsonProperty("suspended")
    SUSPENDED,
    @JsonProperty("calculated")
    CALCULATED,
    @JsonProperty("held")
    HELD,
    /** A status this client does not know; the order must be looked at again. */
    @JsonEnumDefaultValue
    UNRECOGNIZED
}
