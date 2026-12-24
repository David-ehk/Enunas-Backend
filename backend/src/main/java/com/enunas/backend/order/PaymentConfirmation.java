package com.enunas.backend.order;

/** What a provider's answer about a payment did to the order. */
public enum PaymentConfirmation {
    /** This call moved the order from PENDING to PAID. */
    CONFIRMED,
    /** This call recorded money for an order that will not be fulfilled; it goes back to the customer. */
    REFUND_REQUIRED,
    /** Paid at the provider, but not with the expected amount: nothing was confirmed. */
    AMOUNT_MISMATCH,
    /** This call confirmed no payment: not paid, or another call was first. */
    NOT_CONFIRMED
}
