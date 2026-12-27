package com.enunas.backend.order;

import com.enunas.backend.exception.PaymentRetryLaterException;
import com.enunas.backend.payment.Payment;
import com.enunas.backend.payment.PaymentRepository;
import com.enunas.backend.payment.RefundVerifier;
import com.enunas.backend.payment.alert.PaymentAlert;
import com.enunas.backend.payment.alert.PaymentAlertRepository;
import com.enunas.backend.payment.alert.PaymentAlertService;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;

import java.math.BigDecimal;
import java.util.List;

/**
 * Decides whether money may leave. Two steps around every refund an admin sends: {@link #askMollie} outside
 * any transaction, then {@link #assertWithinPayment} under the order's lock, before the claim is committed.
 */
@Slf4j
@Component
@RequiredArgsConstructor
class RefundGuard {

    private final PaymentRepository paymentRepository;
    private final PaymentAlertService paymentAlertService;
    private final PaymentAlertRepository alertRepository;
    private final ReturnOrderRepository returnOrderRepository;
    private final OrderShippingSnapshotRepository orderShippingSnapshotRepository;

    /**
     * Asks the provider what already went back, so that a refund made there is flagged before the app
     * sends one. Without an answer nothing may be sent.
     */
    void askMollie(Long orderId) {
        Payment payment = paymentRepository.findByOrderId(orderId).orElse(null);
        if (payment == null || payment.getPaidAt() == null || payment.getTransactionId() == null) return;
        try {
            paymentAlertService.detect(payment);
        } catch (PaymentRetryLaterException e) {
            throw e;
        } catch (RuntimeException e) {
            log.error("REFUND_CHECK_FAILED: payment {}: {}", payment.getTransactionId(), e.getMessage());
            throw new IllegalStateException(RefundVerifier.NO_ANSWER, e);
        }
    }

    /**
     * The customer never gets back more than was paid (409). Counted are {@code newRefund}, every refund
     * recorded or claimed on the order (a stuck claim may still have refunded) and the chargebacks. An item
     * cancellation has already stored its claim on the items, so its {@code newRefund} is zero.
     * {@code postage} is the return postage in the new refund, {@code exceptReturnId} the return it is for:
     * its own claim must not count twice.
     *
     * <p>Chargebacks count also after their alert is closed. External refunds do not: a failed refund that was
     * repaid by hand would count twice. The order of the checks decides which text the admin reads: an open
     * cancellation blocks everything else, its refund may be on the way. An open alert is next, that text tells
     * the admin what to do.
     */
    void assertWithinPayment(Order order, Payment payment, BigDecimal newRefund, BigDecimal postage,
                             Long exceptReturnId) {
        order.assertNoOpenCancelClaim();
        assertNoUnclearMoney(order.getId());
        if (order.getRefundTransactionId() != null) {
            throw new IllegalStateException("Es wurde nichts erstattet: Die ganze Bestellung ist schon erstattet. "
                    + "Ist ein Paket noch nicht versendet, soll die Marke es stoppen");
        }
        BigDecimal outgoing = newRefund.add(PaymentRefundStatus.refundedSoFar(order,
                returnOrderRepository.findClaimedByOrderId(order.getId()),
                r -> !r.getId().equals(exceptReturnId), orderShippingSnapshotRepository));
        BigDecimal chargedBack = alertRepository.chargedBack(order.getId());
        BigDecimal excess = outgoing.add(chargedBack).subtract(payment.getAmount());
        if (excess.signum() <= 0) return;
        log.error("REFUND_OVER_PAYMENT: order {} — refunds of {} (postage {}) and chargebacks of {} exceed the payment of {}",
                order.getOrderNumber(), outgoing, postage, chargedBack, payment.getAmount());
        throw new IllegalStateException(excess.compareTo(postage) <= 0
                ? "Rücksendekosten übersteigen den erstattbaren Betrag"
                : "Es wurde nichts erstattet: Zusammen mit Rückbuchungen und früheren Erstattungen wäre es mehr, als der "
                        + "Kunde bezahlt hat. Ist das Paket noch nicht versendet, soll die Marke es stoppen");
    }

    /** An open alert about money that left without the app stops every further refund of the order (409). */
    private void assertNoUnclearMoney(Long orderId) {
        if (alertRepository.existsByOrder_IdAndResolvedAtIsNullAndTypeIn(orderId,
                List.of(PaymentAlert.Type.EXTERNAL_REFUND, PaymentAlert.Type.CHARGEBACK))) {
            throw new IllegalStateException("Für diese Bestellung ist schon Geld zurückgegangen, das noch nicht geklärt "
                    + "ist. Es wurde nichts erstattet. Bitte zuerst unter „Zahlungswarnungen“ klären");
        }
    }
}
