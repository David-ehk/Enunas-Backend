package com.enunas.backend.order;

import com.enunas.backend.user.EmailService;
import com.enunas.backend.user.EmailTemplates;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;
import org.springframework.transaction.event.TransactionPhase;
import org.springframework.transaction.event.TransactionalEventListener;

import java.math.BigDecimal;
import java.util.Map;
import java.util.stream.Collectors;

/**
 * Confirms a captured payment to the customer. Best-effort: an SMTP failure is logged and
 * swallowed, same as {@link RefundCompletedEmailListener} / {@link ReturnApprovedEmailListener} —
 * it must never undo an already-committed PENDING → PAID transition.
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class OrderConfirmationEmailListener {

    private final EmailService emailService;

    private final EmailTemplates templates;

    @TransactionalEventListener(phase = TransactionPhase.AFTER_COMMIT)
    public void onOrderConfirmed(OrderConfirmationEvent event) {
        try {
            String currency = event.currency();
            String items = event.items().stream()
                    .map(item -> EmailTemplates.itemRow(
                            (item.quantity() > 1 ? item.quantity() + "× " : "") + item.productName(),
                            item.color() + " · Größe " + item.size(),
                            EmailTemplates.money(item.lineTotal(), currency), item.imageUrl()))
                    .collect(Collectors.joining());

            StringBuilder summary = new StringBuilder();
            summary.append(EmailTemplates.row("Zwischensumme", EmailTemplates.money(event.subtotal(), currency), false));
            summary.append(EmailTemplates.row("Versand", shippingCost(event.shippingTotal(), currency), false));
            if (event.discountAmount() != null && event.discountAmount().signum() > 0) {
                summary.append(EmailTemplates.row("Rabatt", "−" + EmailTemplates.money(event.discountAmount(), currency), false));
            }
            summary.append(EmailTemplates.row("Gesamt inkl. MwSt.", EmailTemplates.money(event.total(), currency), true));

            // Per-brand shipping breakdown only exists (non-empty) on a multi-brand order; the
            // address block only when the order has one. Both are optional full rows.
            String extra = (event.shippingBreakdown().isEmpty() ? "" : EmailTemplates.table("Versand je Marke",
                    event.shippingBreakdown().stream()
                            .map(s -> EmailTemplates.row(s.brandName(), shippingCost(s.amount(), s.currency()), false))
                            .collect(Collectors.joining())))
                    + (event.shippingAddressBlock() == null || event.shippingAddressBlock().isBlank() ? ""
                    : EmailTemplates.block("Lieferadresse", event.shippingAddressBlock()));

            // TODO(ISS-0026): harmonised warranty notice, Implementing Regulation (EU) 2025/1960, official
            // German template, supplied by owner. Do not invent.
            String html = templates.render("order-confirmation", Map.of(
                    "orderNumber", event.orderNumber(),
                    "date", EmailTemplates.date(event.orderedAt()),
                    "itemsHtml", items,
                    "summaryHtml", summary.toString(),
                    "extraHtml", extra));

            emailService.sendHtmlEmail(event.buyerEmail(), "Bestellbestätigung " + event.orderNumber(), html);

            log.info("Order confirmation email sent to {} for order {}",
                    event.buyerEmail(), event.orderNumber());
        } catch (Exception ex) {
            // EMAIL_DELIVERY_FAILURE — stable marker for a log-based alert (e.g. CloudWatch Logs
            // metric filter). Payment is already captured; only the confirmation email failed.
            log.error("EMAIL_DELIVERY_FAILURE type=order-confirmation order={} reason={}",
                    event.orderNumber(), ex.getMessage());
        }
    }

    private static String shippingCost(BigDecimal amount, String currency) {
        return amount == null || amount.signum() == 0 ? "Kostenlos" : EmailTemplates.money(amount, currency);
    }
}
