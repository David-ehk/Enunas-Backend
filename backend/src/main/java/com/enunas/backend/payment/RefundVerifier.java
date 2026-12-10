package com.enunas.backend.payment;

import com.enunas.backend.exception.PaymentRejectedException;
import com.enunas.backend.exception.PaymentRetryLaterException;

import java.math.BigDecimal;

public final class RefundVerifier {
    private RefundVerifier() {}

    /** Shared by return and item-cancellation reconcile: the refund must exist, belong to this payment, match the amount and not have failed. */
    public static void verify(PaymentProvider paymentProvider, String transactionId, BigDecimal total, String refundId) {
        RefundStatusResult status;
        try {
            status = paymentProvider.getRefundStatus(transactionId, refundId);
        } catch (PaymentRetryLaterException e) {
            throw e;
        } catch (PaymentRejectedException e) {
            throw new IllegalStateException("Mollie has no refund " + refundId + " on this payment: " + e.getMessage());
        }
        if (!transactionId.equals(status.paymentId())) {
            throw new IllegalStateException("Refund " + refundId + " belongs to payment " + status.paymentId()
                    + ", not " + transactionId + ".");
        }
        if (status.amount() == null || status.amount().compareTo(total) != 0) {
            throw new IllegalStateException("Refund " + refundId + " is for " + status.amount()
                    + ", the claim is for " + total + ".");
        }
        if (status.isFinalFailure()) {
            throw new IllegalStateException("Refund " + refundId + " has " + status.status()
                    + " at Mollie — it moved no money, so it cannot be recorded. Use RELEASE instead.");
        }
    }
}
