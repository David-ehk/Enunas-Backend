package com.enunas.backend.order;

import com.enunas.backend.user.EmailService;
import com.enunas.backend.user.EmailTemplates;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;
import org.springframework.transaction.event.TransactionPhase;
import org.springframework.transaction.event.TransactionalEventListener;

import java.util.Map;
import java.util.stream.Collectors;

/**
 * Tells the customer which items were cancelled and refunded, and tells the brand which items not
 * to ship. Best-effort: an SMTP failure is logged and swallowed. The brand mail is ADVISORY — the
 * hard guarantee that a cancelled item never ships is OrderService's shipment guard (spec D17/D18).
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class OrderItemsCancelledEmailListener {

    private final EmailService emailService;
    private final EmailTemplates templates;

    @TransactionalEventListener(phase = TransactionPhase.AFTER_COMMIT)
    public void onItemsCancelled(OrderItemsCancelledEvent event) {
        try {
            emailService.sendHtmlEmail(
                    event.buyerEmail(),
                    "Artikel aus Bestellung " + event.orderNumber() + " storniert",
                    templates.render("items-cancelled-customer", Map.of(
                            "orderNumber", event.orderNumber(),
                            "itemsHtml", itemRows(event, "Marke: " + event.brandName()),
                            "infoHtml", EmailTemplates.row("Erstattung",
                                    EmailTemplates.money(event.refundAmount(), event.currency()), true))));
        } catch (Exception ex) {
            log.error("EMAIL_DELIVERY_FAILURE type=items-cancelled-customer order={} reason={}",
                    event.orderNumber(), ex.getMessage());
        }
        try {
            emailService.sendHtmlEmail(
                    event.brandEmail(),
                    "Stornierung: Bestellung " + event.orderNumber(),
                    templates.render("items-cancelled-brand", Map.of(
                            "orderNumber", event.orderNumber(),
                            "brandName", event.brandName(),
                            "itemsHtml", itemRows(event, "Storniert"))));
        } catch (Exception ex) {
            log.error("EMAIL_DELIVERY_FAILURE type=items-cancelled-brand order={} reason={}",
                    event.orderNumber(), ex.getMessage());
        }
    }

    private static String itemRows(OrderItemsCancelledEvent event, String meta) {
        return event.itemDescriptions().stream().map(d -> EmailTemplates.itemRow(d, meta, null))
                .collect(Collectors.joining());
    }
}
