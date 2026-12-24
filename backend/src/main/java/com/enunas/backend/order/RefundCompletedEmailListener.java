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
 * Confirms a completed refund to the customer. Before this, a successful refund
 * produced only a log line — the customer was never told their money came back. Best-effort: an
 * SMTP failure is logged and swallowed, same as {@link ReturnApprovedEmailListener} — it must never
 * roll back an already-committed refund.
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class RefundCompletedEmailListener {

    private final EmailService emailService;
    private final EmailTemplates templates;

    @TransactionalEventListener(phase = TransactionPhase.AFTER_COMMIT)
    public void onRefundCompleted(RefundCompletedEvent event) {
        try {
            String brand = event.brandName() != null ? event.brandName() : "dem Verkäufer";
            String amount = EmailTemplates.money(event.refundAmount(), event.currency());
            emailService.sendHtmlEmail(
                    event.buyerEmail(),
                    "Rückerstattung für Bestellung " + event.orderNumber() + " abgeschlossen",
                    templates.render("refund-completed", Map.of(
                            "orderNumber", event.orderNumber(),
                            "amount", amount,
                            "infoHtml", EmailTemplates.row("Retourennummer", event.returnNumber(), false)
                                    + EmailTemplates.row("Marke", brand, false)
                                    + EmailTemplates.row("Erstatteter Betrag", amount, true))));
        } catch (Exception ex) {
            // EMAIL_DELIVERY_FAILURE — stable marker for a log-based alert (e.g. CloudWatch Logs
            // metric filter). The refund is already persisted; only the customer notification failed.
            log.error("EMAIL_DELIVERY_FAILURE type=refund-completed order={} return={} reason={}",
                    event.orderNumber(), event.returnNumber(), ex.getMessage());
        }
    }
}
