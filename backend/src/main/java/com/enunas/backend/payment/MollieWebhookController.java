package com.enunas.backend.payment;

import com.enunas.backend.order.OrderService;
import com.enunas.backend.order.ReturnRefundService;
import com.enunas.backend.payment.alert.PaymentAlertService;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

@Slf4j
@RestController
@RequestMapping("/webhooks/mollie")
@RequiredArgsConstructor
public class MollieWebhookController {

    private final PaymentRepository paymentRepository;
    private final PaymentProvider paymentProvider;
    private final OrderService orderService;
    private final ReturnRefundService returnRefundService;
    private final PaymentAlertService paymentAlertService;

    /**
     * Mollie posts id=<molliePaymentId> (form-encoded) when payment status changes.
     * We re-fetch from the payment provider to verify status and amount before updating the order.
     * Idempotent: duplicate calls for an already-processed payment are silently accepted.
     */
    @PostMapping
    public ResponseEntity<Void> handleWebhook(@RequestParam String id) {
        Payment payment = paymentRepository.findByTransactionId(id).orElse(null);
        if (payment == null) {
            // Apple Pay is paid during create, so this can beat attachProviderPayment: 404 = Mollie retries.
            log.warn("Mollie webhook: no payment record for id={} — answering 404 so Mollie retries", id);
            return ResponseEntity.notFound().build();
        }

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

        PaymentDetails details;
        try {
            details = paymentProvider.getPaymentDetails(id);
        } catch (Exception e) {
            log.error("Mollie webhook: failed to fetch payment {} from provider: {}", id, e.getMessage());
            return ResponseEntity.internalServerError().build();
        }

        if (!details.isPaid()) {
            log.info("Mollie webhook: payment {} not paid — no confirmation", id);
            // A payment captured earlier (e.g. since refunded) can still be charged back.
            return checkReversals(id);
        }

        if (payment.getAmount().compareTo(details.amount()) != 0) {
            log.error("Mollie webhook: AMOUNT MISMATCH for payment {} — expected {} {}, got {} {}",
                    id, payment.getAmount(), payment.getCurrency(),
                    details.amount(), payment.getCurrency());
            return ResponseEntity.badRequest().build();
        }

        try {
            orderService.confirmPaymentByWebhook(payment.getOrder().getId());
            log.info("Mollie webhook: order {} marked PAID via payment {}",
                    payment.getOrder().getOrderNumber(), id);
        } catch (Exception e) {
            log.error("Mollie webhook: failed to confirm payment {} for order {}: {}",
                    id, payment.getOrder().getOrderNumber(), e.getMessage());
            return ResponseEntity.internalServerError().build();
        }

        return checkReversals(id);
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
            }
            return ResponseEntity.ok().build();
        } catch (Exception e) {
            log.error("Mollie webhook: reversal check failed for payment {}: {}", id, e.getMessage());
            return ResponseEntity.internalServerError().build();
        }
    }
}
