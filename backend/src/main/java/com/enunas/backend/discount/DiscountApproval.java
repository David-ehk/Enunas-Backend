package com.enunas.backend.discount;

/** Enunas' decision on a brand's offer, beside the brand's own switch {@code active}. */
public enum DiscountApproval {
    WAITING, APPROVED, REJECTED, BLOCKED
}
