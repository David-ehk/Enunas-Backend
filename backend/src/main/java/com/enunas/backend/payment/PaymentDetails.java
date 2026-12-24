package com.enunas.backend.payment;

import java.math.BigDecimal;
import java.util.Set;

/**
 * What the provider says about a payment.
 *
 * @param status Mollie's own word (open, pending, authorized, paid, canceled, expired, failed). Kept as
 *               text: a word we don't know means "not over yet", never "over".
 * @param method Mollie's method id, null while the customer has not chosen one
 */
public record PaymentDetails(
        String status,
        String method,
        BigDecimal amount,
        String orderNumber
) {
    private static final Set<String> ENDED = Set.of("canceled", "expired", "failed");

    /** For callers that only know paid or not. */
    public PaymentDetails(boolean paid, BigDecimal amount, String orderNumber) {
        this(paid ? "paid" : "open", null, amount, orderNumber);
    }

    public boolean isPaid() {
        return "paid".equals(status);
    }

    /** Definitive: this payment can no longer be paid. */
    public boolean hasEnded() {
        return ENDED.contains(status);
    }

    /** Guards every confirmation: money that is not exactly the expected amount confirms nothing. */
    public boolean hasAmount(BigDecimal expected) {
        return amount.compareTo(expected) == 0;
    }

    /**
     * The customer chose bank transfer and the money is not here yet. Mollie's docs do not say whether
     * that is "open" or "pending", so both count.
     */
    public boolean awaitsBankTransfer() {
        return "banktransfer".equals(method) && ("open".equals(status) || "pending".equals(status));
    }
}
