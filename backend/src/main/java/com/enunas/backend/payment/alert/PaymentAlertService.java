package com.enunas.backend.payment.alert;

import java.util.Optional;
import com.enunas.backend.ledger.LedgerService;
import com.enunas.backend.ledger.NegativeBalanceAlert;
import com.enunas.backend.order.Order;
import com.enunas.backend.payment.Payment;
import com.enunas.backend.payment.PaymentProvider;
import com.enunas.backend.payment.ProviderReversal;
import com.enunas.backend.payment.RefundStatusResult;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.List;

/**
 * Flags chargebacks and refunds made outside the app. A new chargeback on an order without earlier
 * refunds is booked against the brand (Enunas bears Mollie's fee, not booked); external refunds stay
 * flag-only.
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class PaymentAlertService {

    /** The claim key of the automatic refund of a whole order is this plus the order number; it is sent once. */
    public static final String AUTO_REFUND_KEY = "late-refund-";

    /** German, no full stop at the end: the website adds it. */
    private static final String UNCLEAR_REFUND = "Ergebnis unklar: Mollie hat auf die automatische Erstattung nicht "
            + "geantwortet. Bitte zuerst in Mollie prüfen, ob das Geld schon zurückgegangen ist";

    private final PaymentAlertRepository alertRepository;
    private final PaymentProvider paymentProvider;
    private final LedgerService ledgerService;
    private final NegativeBalanceAlert negativeBalanceAlert;

    /**
     * Not {@code @Transactional}: the provider call must not hold a DB connection, and each alert
     * commits on its own. Throws on failure so the webhook answers 500 and Mollie redelivers; the
     * unique provider reference makes the redelivery harmless.
     */
    public void detect(Payment payment) {
        detectFailedRefunds(payment);
        for (ProviderReversal reversal : paymentProvider.listReversals(payment.getTransactionId())) {
            boolean chargeback = reversal.type() == ProviderReversal.Type.CHARGEBACK;
            if (!chargeback && alertRepository.isRefundKnownToApp(reversal.reference(), reversal.claimKey())) continue;
            if (alertRepository.existsByProviderReference(reversal.reference())) continue;
            if (reversal.claimKey() != null && reversal.claimKey().startsWith(AUTO_REFUND_KEY)
                    && alertRepository.existsByOrder_IdAndType(payment.getOrder().getId(),
                            PaymentAlert.Type.REFUND_UNCLEAR)) continue;

            Booking booking = chargeback ? bookChargeback(payment.getOrder(), reversal) : null;
            alertRepository.save(PaymentAlert.builder()
                    .order(payment.getOrder())
                    .type(chargeback ? PaymentAlert.Type.CHARGEBACK : PaymentAlert.Type.EXTERNAL_REFUND)
                    .providerReference(reversal.reference())
                    .amount(reversal.amount())
                    .detectedAt(LocalDateTime.now())
                    .bookingStatus(booking == null ? null : booking.status())
                    .bookingNote(booking == null ? null : booking.note())
                    .build());
            log.error("EXTERNAL_REVERSAL: {} {} of {} on payment {} — {}; an admin has to handle it",
                    reversal.type(), reversal.reference(), reversal.amount(), payment.getTransactionId(),
                    booking == null ? "not booked, brand balance unchanged" : booking.describe());
        }
    }

    /** Outcome of booking a chargeback; {@code note} is only set for FAILED. */
    private record Booking(PaymentAlert.BookingStatus status, String note) {
        String describe() {
            return note == null ? status.name() : status + ": " + note;
        }
    }

    /** Books the chargeback against the brand(s), capped at the order total. */
    private Booking bookChargeback(Order order, ProviderReversal chargeback) {
        if (!ledgerService.isRefundAlreadyRecorded(chargeback.reference())) {   // else: booked earlier, alert never saved
            if (ledgerService.hasRefunds(order.getId())) {
                return new Booking(PaymentAlert.BookingStatus.SKIPPED_PRIOR_REFUNDS, null);
            }
            try {
                ledgerService.recordRefund(order, chargeback.amount().min(order.getTotal()), chargeback.reference());
            } catch (RuntimeException e) {
                String note = String.valueOf(e.getMessage());
                return new Booking(PaymentAlert.BookingStatus.FAILED, note.length() > 500 ? note.substring(0, 500) : note);
            }
        }
        negativeBalanceAlert.check(ledgerService.brandIdsOf(order),
                "dem Chargeback %s (Bestellung %s)".formatted(chargeback.reference(), order.getOrderNumber()));
        return new Booking(PaymentAlert.BookingStatus.BOOKED, null);
    }

    /** Mollie refused the automatic refund of this payment: the customer did not get the money back. */
    public void refundRejected(Order order, Payment payment) {
        saveRefundAlert(order, PaymentAlert.Type.ORDER_REFUND_FAILED, payment.getTransactionId(), payment.getAmount(), null);
    }

    /** Nobody knows whether the automatic refund of this payment went out. */
    public void refundUnclear(Order order, Payment payment) {
        saveRefundAlert(order, PaymentAlert.Type.REFUND_UNCLEAR, payment.getTransactionId(), payment.getAmount(),
                UNCLEAR_REFUND);
    }

    /** The id of the refund with this claim key, empty when Mollie has none. */
    public Optional<String> findRefund(Payment payment, String claimKey) {
        return paymentProvider.listReversals(payment.getTransactionId()).stream()
                .filter(r -> claimKey.equals(r.claimKey())).map(ProviderReversal::reference).findFirst();
    }

    private void saveRefundAlert(Order order, PaymentAlert.Type type, String reference, BigDecimal amount, String note) {
        alertRepository.save(PaymentAlert.builder().order(order).type(type)
                .providerReference(reference).amount(amount).detectedAt(LocalDateTime.now()).bookingNote(note).build());
    }

    /**
     * Item and whole-order cancellations finalize at once, so a refund Mollie later fails or cancels would go unnoticed
     * and the customer would never get the money. Each such refund is flagged once.
     */
    public void detectFailedRefunds(Payment payment) {
        for (String refundId : alertRepository.refundIdsToCheck(payment.getOrder().getId())) {
            if (alertRepository.existsByProviderReference(refundId)) continue;
            RefundStatusResult status;
            try {
                status = paymentProvider.getRefundStatus(payment.getTransactionId(), refundId);
                if (!status.isFinalFailure()) continue;
            } catch (RuntimeException e) {   // best effort: must not skip the reversal check or fail the webhook
                log.error("ITEM_CANCEL_REFUND_CHECK_FAILED: refund {} on payment {}: {}", refundId,
                        payment.getTransactionId(), e.getMessage());
                continue;
            }
            PaymentAlert.Type type = alertRepository.isWholeOrderRefund(payment.getOrder().getId(), refundId)
                    ? PaymentAlert.Type.ORDER_REFUND_FAILED : PaymentAlert.Type.ITEM_REFUND_FAILED;
            saveRefundAlert(payment.getOrder(), type, refundId, status.amount(), null);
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
