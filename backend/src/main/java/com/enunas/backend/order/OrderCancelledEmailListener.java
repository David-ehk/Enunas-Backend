package com.enunas.backend.order;

import com.enunas.backend.user.EmailService;
import com.enunas.backend.user.EmailTemplates;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;
import org.springframework.transaction.event.TransactionPhase;
import org.springframework.transaction.event.TransactionalEventListener;

import java.util.Map;

/**
 * Notifies the buyer that an admin cancelled their order, AFTER the cancellation transaction
 * commits. Best-effort: an SMTP failure is logged and swallowed — it must never undo an
 * already-committed CANCELLED transition or the discount-usage release that came with it.
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class OrderCancelledEmailListener {

    private final EmailService emailService;
    private final EmailTemplates templates;

    @TransactionalEventListener(phase = TransactionPhase.AFTER_COMMIT)
    public void onOrderCancelled(OrderCancelledEvent event) {
        try {
            StringBuilder info = new StringBuilder(EmailTemplates.row("Grund", reasonLabel(event.reason()), false));
            if (event.note() != null && !event.note().isBlank()) {
                info.append(EmailTemplates.row("Hinweis", event.note(), false));
            }
            String refundNote = "";
            if (event.refundAmount() != null) {
                info.append(EmailTemplates.row("Erstattung", EmailTemplates.money(event.refundAmount(), event.currency()), true));
                refundNote = "<p style=\"margin:0 0 20px;font-family:Arial,Helvetica,sans-serif;font-size:15px;line-height:24px;color:#2D2D2D\">"
                        + "Wir erstatten den Betrag auf dein ursprüngliches Zahlungsmittel. Das dauert je nach Bank 5–10 Werktage.</p>";
            }

            emailService.sendHtmlEmail(
                    event.buyerEmail(),
                    "Bestellung " + event.orderNumber() + " storniert",
                    templates.render("order-cancelled", Map.of(
                            "orderNumber", event.orderNumber(),
                            "infoHtml", info.toString(),
                            "refundNoteHtml", refundNote)));

            log.info("Order-cancellation email sent to {} for order {}", event.buyerEmail(), event.orderNumber());
        } catch (Exception ex) {
            // EMAIL_DELIVERY_FAILURE — stable marker for a log-based alert (e.g. CloudWatch Logs
            // metric filter). The cancellation is already persisted; only the buyer notification failed.
            log.error("EMAIL_DELIVERY_FAILURE type=order-cancelled order={} reason={}",
                    event.orderNumber(), ex.getMessage());
        }
    }

    private static String reasonLabel(CancelReason reason) {
        return switch (reason) {
            case OUT_OF_STOCK -> "Artikel nicht mehr verfügbar";
            case CUSTOMER_REQUEST -> "Auf deinen Wunsch";
            case TECHNICAL_ERROR -> "Technischer Fehler";
            case FRAUD_SUSPICION -> "Sicherheitsprüfung";
            case OTHER -> "Sonstiger Grund";
        };
    }
}
