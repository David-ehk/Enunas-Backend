package com.enunas.backend.payment;

import com.enunas.backend.exception.PaymentRejectedException;
import com.enunas.backend.exception.PaymentRetryLaterException;

import java.math.BigDecimal;
import java.util.List;

public final class RefundVerifier {
    /** German, shown to the admin as it is. */
    public static final String NO_ANSWER = "Mollie konnte nicht geprüft werden. Es wurde nichts geändert und nichts "
            + "erstattet. Bitte in einigen Minuten erneut versuchen";

    private RefundVerifier() {}

    /** First check of a reconcile, before the claim is even looked up (400). */
    public static void requireRefundId(boolean record, String refundId) {
        if (record && (refundId == null || refundId.isBlank())) {
            throw new IllegalArgumentException("RECORD needs the refund id from Mollie.");
        }
    }

    /**
     * Asks Mollie whether a stuck claim may be closed the way the admin decided: RECORD with this refund, or
     * RELEASE. Call it outside any transaction, and check the claim again under the lock afterwards.
     */
    public static void check(PaymentProvider paymentProvider, boolean record, String transactionId, BigDecimal amount,
                             String claimKey, String refundId) {
        if (record) verify(paymentProvider, transactionId, amount, refundId);
        else assertNoneExists(paymentProvider, transactionId, claimKey);
    }

    /** Before a stuck claim is undone: a refund sent for it must not exist, or the money would go out again. */
    private static void assertNoneExists(PaymentProvider paymentProvider, String transactionId, String claimKey) {
        List<ProviderReversal> reversals;
        try {
            reversals = paymentProvider.listReversals(transactionId);
        } catch (PaymentRetryLaterException e) {
            throw e;
        } catch (RuntimeException e) {
            throw new IllegalStateException(NO_ANSWER, e);
        }
        reversals.stream().filter(r -> claimKey.equals(r.claimKey())).findAny().ifPresent(r -> {
            throw new IllegalStateException("In Mollie gibt es dazu schon die Erstattung " + r.reference()
                    + ". Bitte diese Erstattung erfassen statt die Freigabe zurückzunehmen");
        });
    }

    /** Shared by return and item-cancellation reconcile: the refund must exist, belong to this payment, match the amount and not have failed. */
    private static void verify(PaymentProvider paymentProvider, String transactionId, BigDecimal total, String refundId) {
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
