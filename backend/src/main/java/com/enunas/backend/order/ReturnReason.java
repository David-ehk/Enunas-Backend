package com.enunas.backend.order;

public enum ReturnReason {
    // Rückgabe-Grund
        WRONG_SIZE,
        WRONG_COLOR,
        DAMAGED,
        DEFECTIVE,
        NOT_AS_DESCRIBED,
        NO_LONGER_WANTED,
        WITHDRAWAL,
        OTHER;

    /** Seller-at-fault reasons: the customer's return postage is refundable. */
    public boolean isFaulty() {
        return this == DAMAGED || this == DEFECTIVE || this == NOT_AS_DESCRIBED;
    }
}
