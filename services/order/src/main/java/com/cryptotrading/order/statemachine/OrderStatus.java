package com.cryptotrading.order.statemachine;

/**
 * Local order status (design.md 5.3.1). {@link #rank()} orders the statuses along the lifecycle: a status update
 * only moves to a higher rank, so stale and repeated reports are ignored. All final statuses share the highest
 * rank, so nothing leaves them. The ranks are repeated in the generated column {@code orders.status_rank}.
 */
public enum OrderStatus {
    NEW(0),
    FUNDS_FROZEN(1),
    SUBMITTING(2),
    UNKNOWN(3),
    ACCEPTED(4),
    PARTIALLY_FILLED(5),
    CANCEL_REQUESTED(6),
    REJECTED_LOCAL(OrderStatus.FINAL_RANK),
    REJECTED(OrderStatus.FINAL_RANK),
    FILLED(OrderStatus.FINAL_RANK),
    CANCELED(OrderStatus.FINAL_RANK),
    EXPIRED(OrderStatus.FINAL_RANK);

    /** Rank of every final status. */
    public static final int FINAL_RANK = 7;

    private final int rank;

    OrderStatus(int rank) {
        this.rank = rank;
    }

    public int rank() {
        return rank;
    }

    public boolean isFinal() {
        return rank == FINAL_RANK;
    }
}
