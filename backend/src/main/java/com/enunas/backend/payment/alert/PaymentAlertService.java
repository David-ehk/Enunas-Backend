package com.enunas.backend.payment.alert;

import com.enunas.backend.payment.Payment;
import com.enunas.backend.payment.PaymentProvider;
import com.enunas.backend.payment.ProviderReversal;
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
