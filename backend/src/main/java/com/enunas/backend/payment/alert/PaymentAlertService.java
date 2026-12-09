package com.enunas.backend.payment.alert;

import com.enunas.backend.payment.Payment;
import com.enunas.backend.payment.PaymentProvider;
import com.enunas.backend.payment.ProviderReversal;
import com.enunas.backend.payment.RefundStatusResult;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.LocalDateTime;
import java.util.List;

/**
 * Flags chargebacks and refunds made outside the app. Detection only — it never books to the ledger
 * or touches brand balances, because who bears a chargeback is a business decision.
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class PaymentAlertService {

    private final PaymentAlertRepository alertRepository;
    private final PaymentProvider paymentProvider;

    /**
     * Not {@code @Transactional}: the provider call must not hold a DB connection, and each alert
     * commits on its own. Throws on failure so the webhook answers 500 and Mollie redelivers; the
     * unique provider reference makes the redelivery harmless.
     */
    public void detect(Payment payment) {
        detectFailedItemRefunds(payment);
        for (ProviderReversal reversal : paymentProvider.listReversals(payment.getTransactionId())) {
            boolean chargeback = reversal.type() == ProviderReversal.Type.CHARGEBACK;
            if (!chargeback && alertRepository.isRefundKnownToApp(reversal.reference())) continue;
            if (alertRepository.existsByProviderReference(reversal.reference())) continue;

            alertRepository.save(PaymentAlert.builder()
                    .order(payment.getOrder())
                    .type(chargeback ? PaymentAlert.Type.CHARGEBACK : PaymentAlert.Type.EXTERNAL_REFUND)
                    .providerReference(reversal.reference())
                    .amount(reversal.amount())
                    .detectedAt(LocalDateTime.now())
                    .build());
            log.error("EXTERNAL_REVERSAL: {} {} of {} on payment {} — not booked, brand balance unchanged;"
                    + " an admin has to handle it", reversal.type(), reversal.reference(), reversal.amount(),
                    payment.getTransactionId());
        }
    }

    /**
     * Item cancellations finalize at once, so a refund Mollie later fails or cancels would go unnoticed
     * and the customer would never get the money. Each such refund is flagged once.
     */
    private void detectFailedItemRefunds(Payment payment) {
        for (String refundId : alertRepository.itemRefundIds(payment.getOrder().getId())) {
            if (alertRepository.existsByProviderReference(refundId)) continue;
            RefundStatusResult status;
            try {
                status = paymentProvider.getRefundStatus(payment.getTransactionId(), refundId);
            } catch (RuntimeException e) {   // best effort: must not skip the reversal check or fail the webhook
                log.error("ITEM_CANCEL_REFUND_CHECK_FAILED: refund {} on payment {}: {}", refundId,
                        payment.getTransactionId(), e.getMessage());
                continue;
            }
            if (!status.isFinalFailure()) continue;
            alertRepository.save(PaymentAlert.builder().order(payment.getOrder()).type(PaymentAlert.Type.ITEM_REFUND_FAILED)
                    .providerReference(refundId).amount(status.amount()).detectedAt(LocalDateTime.now()).build());
            log.error("ITEM_CANCEL_REFUND_FAILED: refund {} of {} on payment {} is {} at the provider — the customer "
                    + "did not get this money back; an admin has to handle it", refundId, status.amount(),
                    payment.getTransactionId(), status.status());
        }
    }

    @Transactional(readOnly = true)
    public List<PaymentAlertDto> openAlerts() {
        return alertRepository.findByResolvedAtIsNullOrderByDetectedAtDesc().stream()
                .map(PaymentAlertDto::from).toList();
    }

    /** Marks the alert handled. It records that someone dealt with it; it moves no money. */
    @Transactional
    public PaymentAlertDto resolve(Long id, String note, String adminEmail) {
        PaymentAlert alert = alertRepository.findById(id)
                .orElseThrow(() -> new IllegalArgumentException("Payment alert not found: " + id));
        if (alert.getResolvedAt() != null) {
            throw new IllegalStateException("Payment alert " + id + " is already resolved.");
        }
        alert.setResolvedAt(LocalDateTime.now());
        alert.setResolvedByAdminEmail(adminEmail);
        alert.setResolutionNote(note);
        return PaymentAlertDto.from(alert);
    }
}
