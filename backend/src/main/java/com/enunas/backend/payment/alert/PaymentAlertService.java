package com.enunas.backend.payment.alert;

import com.enunas.backend.exception.PaymentRetryLaterException;
import com.enunas.backend.ledger.LedgerService;
import com.enunas.backend.ledger.NegativeBalanceAlert;
import com.enunas.backend.order.Order;
import com.enunas.backend.payment.Payment;
import com.enunas.backend.payment.PaymentProvider;
import com.enunas.backend.payment.ProviderReversal;
import com.enunas.backend.payment.RefundStatusResult;
import com.enunas.backend.payment.RefundVerifier;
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
        String notRecordedYet = null;
        for (ProviderReversal reversal : paymentProvider.listReversals(payment.getTransactionId())) {
            boolean chargeback = reversal.type() == ProviderReversal.Type.CHARGEBACK;
            if (!chargeback && alertRepository.isRefundKnownToApp(reversal.reference(), reversal.claimKey())) continue;
            if (alertRepository.existsByProviderReference(reversal.reference())) continue;
            if (reversal.claimKey() != null && reversal.claimKey().startsWith(AUTO_REFUND_KEY)) {
                if (alertRepository.existsByProviderReference(payment.getTransactionId())) continue;   // shown as unclear
                if (payment.getPaidAt().isAfter(LocalDateTime.now().minusMinutes(10))) {
                    notRecordedYet = reversal.claimKey();
                    continue;
                }
            }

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
        // The automatic refund exists, but its answer may still be on the way. Mollie redelivers, and by
        // then the refund is stored, alerted, or really unknown.
        if (notRecordedYet != null) {
            throw new IllegalStateException("automatic refund " + notRecordedYet + " is not recorded yet");
        }
    }

    /**
     * Asks the provider what already went back, so that a refund made there is flagged before the app
     * sends one. Without an answer nothing may be sent. Call it outside any transaction, and
     * {@link #assertWithinPayment} afterwards, under the order's lock.
     */
    public void askBeforeRefund(Payment payment) {
        if (payment.getPaidAt() == null || payment.getTransactionId() == null) return;
        try {
            detect(payment);
        } catch (PaymentRetryLaterException e) {
            throw e;
        } catch (RuntimeException e) {
            log.error("REFUND_CHECK_FAILED: payment {}: {}", payment.getTransactionId(), e.getMessage());
            throw new IllegalStateException(RefundVerifier.NO_ANSWER, e);
        }
    }

    /** An open alert about money that left without the app stops every further refund of the order (409). */
    private void assertNoUnclearMoney(Long orderId) {
        if (alertRepository.existsByOrder_IdAndResolvedAtIsNullAndTypeIn(orderId,
                List.of(PaymentAlert.Type.EXTERNAL_REFUND, PaymentAlert.Type.CHARGEBACK))) {
            throw new IllegalStateException("Für diese Bestellung ist schon Geld zurückgegangen, das noch nicht geklärt "
                    + "ist. Es wurde nichts erstattet. Bitte zuerst unter „Zahlungswarnungen“ klären");
        }
    }

    /**
     * The customer never gets back more than was paid (409). {@code outgoing} is every refund recorded,
     * claimed or about to be sent, the new one included; {@code postage} is the return postage in the new one.
     * Chargebacks count also after their alert is closed. External refunds do not: a failed refund that was
     * repaid by hand would count twice. Call it under the lock the claim is stored under.
     * An open cancellation of the whole order blocks everything else, its refund may be on the way.
     * An open alert is refused next: that text tells the admin what to do.
     */
    public void assertWithinPayment(Order order, Payment payment, BigDecimal outgoing, BigDecimal postage) {
        order.assertNoOpenCancelClaim();
        assertNoUnclearMoney(order.getId());
        if (order.getRefundTransactionId() != null) {
            throw new IllegalStateException("Es wurde nichts erstattet: Die ganze Bestellung ist schon erstattet. "
                    + "Ist ein Paket noch nicht versendet, soll die Marke es stoppen");
        }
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

    /**
     * The customer did not get this money back. {@code reference} is the refund id, or the payment id
     * when no refund exists.
     */
    public void refundFailed(Order order, String reference, BigDecimal amount) {
        saveRefundAlert(order, reference, amount, null);
    }

    /**
     * After a refund without an answer: the id of the refund with this claim key if Mollie has it. Otherwise,
     * also when Mollie does not answer, alerts the admin that the result is unclear and returns null.
     */
    public String findRefundOrAlert(Order order, Payment payment, String claimKey) {
        try {
            for (ProviderReversal reversal : paymentProvider.listReversals(payment.getTransactionId())) {
                if (claimKey.equals(reversal.claimKey())) return reversal.reference();
            }
        } catch (RuntimeException e) {
            log.error("REFUND_CHECK_FAILED: payment {}: {}", payment.getTransactionId(), e.getMessage());
        }
        saveRefundAlert(order, payment.getTransactionId(), payment.getAmount(), UNCLEAR_REFUND);
        return null;
    }

    private void saveRefundAlert(Order order, String reference, BigDecimal amount, String note) {
        alertRepository.save(PaymentAlert.builder().order(order).type(PaymentAlert.Type.ITEM_REFUND_FAILED)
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
            refundFailed(payment.getOrder(), refundId, status.amount());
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
