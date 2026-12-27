package com.enunas.backend.payment;

import com.enunas.backend.order.PaymentConfirmationService;
import com.enunas.backend.order.OrderConfirmationMail;
import com.enunas.backend.order.OrderExpiryService;
import com.enunas.backend.order.PaymentConfirmation;
import com.enunas.backend.order.ReturnRefundService;
import com.enunas.backend.payment.alert.PaymentAlertService;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.math.BigDecimal;

@Slf4j
@RestController
@RequestMapping("/webhooks/mollie")
@RequiredArgsConstructor
public class MollieWebhookController {

    private final PaymentRepository paymentRepository;
    private final PaymentProvider paymentProvider;
    private final OrderExpiryService orderExpiryService;
    private final ReturnRefundService returnRefundService;
    private final PaymentAlertService paymentAlertService;
    private final PaymentConfirmationService paymentConfirmationService;
    private final OrderConfirmationMail orderConfirmationMail;

    /**
     * Mollie posts id=<molliePaymentId> (form-encoded) when payment status changes.
     * We re-fetch from the payment provider to verify status and amount before updating the order.
     * Idempotent: duplicate calls for an already-processed payment are silently accepted.
     */
    @PostMapping
    public ResponseEntity<Void> handleWebhook(@RequestParam String id) {
        Payment payment = paymentRepository.findByTransactionId(id).orElse(null);
        PaymentDetails details = null;
        if (payment == null) {
            // Public endpoint: only something shaped like a Mollie id is worth a lookup there.
            if (!id.matches("tr_[A-Za-z0-9]+")) {
                return ResponseEntity.notFound().build();
            }
            // Apple Pay is charged during create: our answer may be lost, or this may beat the checkout
            // storing the id. The order number in the payment's metadata finds the row.
            try {
                details = paymentProvider.getPaymentDetails(id);
            } catch (Exception e) {
                log.warn("Mollie webhook: unknown payment {} could not be fetched: {}", id, e.getMessage());
            }
            Payment candidate = details == null || details.orderNumber() == null ? null
                    : paymentRepository.findByOrderOrderNumber(details.orderNumber()).orElse(null);
            if (candidate == null) {
                log.warn("Mollie webhook: no payment record for id={} — answering 404 so Mollie retries", id);
                return ResponseEntity.notFound().build();
            }
            if (!details.isPaid()) {
                log.info("Mollie webhook: unknown payment {} for order {} not paid — nothing stored",
                        id, details.orderNumber());
                return ResponseEntity.ok().build();
            }
            if (amountMismatch(candidate, id, details)) {
                return ResponseEntity.badRequest().build();
            }
            // 0 rows: an id is stored already. Ours (checkout was faster) is fine, another one is not.
            if (paymentRepository.attachTransactionId(candidate.getId(), id) == 1) {
                // Before the payment is applied: if that fails, Mollie's repeat finds the id and would not send it.
                orderConfirmationMail.send(candidate.getOrder().getId());
            } else if (paymentRepository.findByTransactionId(id).isEmpty()) {
                log.error("UNLINKED_PAYMENT order={} paymentId={} — paid, but the order already has another"
                        + " payment. Refund manually in Mollie.", details.orderNumber(), id);
                return ResponseEntity.ok().build();
            }
            payment = paymentRepository.findByTransactionId(id).orElseThrow();
        }

        // Read before the calls below: they can clear the session, and the lazy order can't be loaded afterwards.
        Long orderId = payment.getOrder().getId();
        String orderNumber = payment.getOrder().getOrderNumber();
        BigDecimal expected = payment.getAmount();

        // Refund status changes arrive on the payment webhook too — handle them before the PAID no-op.
        try {
            returnRefundService.onProviderRefundStatus(id);
        } catch (Exception e) {
            log.error("Mollie webhook: refund status handling failed for payment {}: {}", id, e.getMessage());
        }

        if (payment.getStatus() == PaymentStatus.PAID) {
            log.info("Mollie webhook: payment {} already processed — checking for reversals only", id);
            return checkReversals(id);
        }

        if (details == null) {
            try {
                details = paymentProvider.getPaymentDetails(id);
            } catch (Exception e) {
                log.error("Mollie webhook: failed to fetch payment {} from provider: {}", id, e.getMessage());
                return ResponseEntity.internalServerError().build();
            }
        }

        try {
            if (orderExpiryService.apply(orderId, id, expected, details) == PaymentConfirmation.AMOUNT_MISMATCH) {
                return ResponseEntity.badRequest().build();
            }
            log.info("Mollie webhook: payment {} is {}, applied to order {}", id, details.status(), orderNumber);
        } catch (Exception e) {
            log.error("Mollie webhook: failed to apply status {} of payment {} to order {}: {}",
                    details.status(), id, orderNumber, e.getMessage());
            return ResponseEntity.internalServerError().build();
        }

        // Also when unpaid: a payment captured earlier (e.g. since refunded) can still be charged back.
        return checkReversals(id);
    }

    /** Before an unknown payment is linked to an order: a wrong amount must not even be stored. */
    private boolean amountMismatch(Payment payment, String id, PaymentDetails details) {
        if (details.hasAmount(payment.getAmount())) return false;
        log.error("Mollie webhook: AMOUNT MISMATCH for payment {} — expected {} {}, got {} {}",
                id, payment.getAmount(), payment.getCurrency(),
                details.amount(), payment.getCurrency());
        return true;
    }

    /**
     * Chargebacks and dashboard refunds reach us only through this webhook. Money can only come back
     * out of a payment that was captured, so unpaid ones are skipped. A failure answers 500: Mollie
     * redelivers, otherwise the one notification we get would be lost.
     */
    private ResponseEntity<Void> checkReversals(String id) {
        try {
            // Re-read: confirmPaymentByWebhook may just have changed the payment.
            Payment payment = paymentRepository.findByTransactionId(id).orElseThrow();
            if (payment.getPaidAt() != null) {
                paymentAlertService.detect(payment);
                paymentConfirmationService.settleLateRefund(payment.getOrder().getId());
            }
            return ResponseEntity.ok().build();
        } catch (Exception e) {
            log.error("Mollie webhook: reversal check failed for payment {}: {}", id, e.getMessage());
            return ResponseEntity.internalServerError().build();
        }
    }
}
