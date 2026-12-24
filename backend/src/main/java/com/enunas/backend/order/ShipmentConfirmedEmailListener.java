package com.enunas.backend.order;

import com.enunas.backend.user.EmailService;
import com.enunas.backend.user.EmailTemplates;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;
import org.springframework.transaction.event.TransactionPhase;
import org.springframework.transaction.event.TransactionalEventListener;
import org.springframework.web.util.HtmlUtils;

import java.util.Map;
import java.util.stream.Collectors;

/**
 * Notifies the buyer that their order shipped, AFTER the shipment-confirmation transaction
 * commits. Best-effort: an SMTP failure is logged and swallowed, same as {@link
 * OrderConfirmationEmailListener} — it must never undo an already-committed PAID → SHIPPED
 * transition.
 *
 * <p>No delivery-address block here, unlike the order-confirmation mail's — {@link
 * ShipmentConfirmedEvent} doesn't carry one, and adding it is a separate change from the HTML
 * redesign this listener went through. The CTA links to the order page, not a
 * carrier tracking page we don't have a real URL for.
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class ShipmentConfirmedEmailListener {

    private static final String MORE_PARCELS = EmailTemplates.note("Bestellungen mit Artikeln mehrerer Marken werden "
            + "getrennt verschickt – für jede Teilsendung erhältst du eine eigene E-Mail mit eigener Sendungsnummer.");

    private final EmailService emailService;

    private final EmailTemplates templates;

    @TransactionalEventListener(phase = TransactionPhase.AFTER_COMMIT)
    public void onShipmentConfirmed(ShipmentConfirmedEvent event) {
        try {
            // Each brand ships its own parcel and triggers its own email. While something still has
            // to be shipped the mail must say "part", or it would claim more than has shipped; once
            // nothing is left it must not, or the customer waits for another parcel.
            String brand = event.brandName();
            String subject = (event.moreToShip() ? "Teilsendung deiner Bestellung " : "Deine Bestellung ")
                    + event.orderNumber() + (brand != null ? " von " + brand : "") + " ist unterwegs";
            String intro = (event.moreToShip() ? "Ein Teil deiner Bestellung" : "Deine Bestellung") + " ist unterwegs"
                    + (brand != null ? " — die Artikel von <strong>" + HtmlUtils.htmlEscape(brand) + "</strong>" : "")
                    + ". Bestellung <strong style=\"white-space:nowrap\">";
            intro += HtmlUtils.htmlEscape(event.orderNumber()) + "</strong>.";

            String items = event.items() == null ? "" : event.items().stream()
                    .map(item -> EmailTemplates.itemRow(
                            (item.quantity() > 1 ? item.quantity() + "× " : "") + item.productName(),
                            item.color() + " · Größe " + item.size(), null, item.imageUrl()))
                    .collect(Collectors.joining());

            // The admin's order-wide SHIPPED override records a dispatch with no carrier and no
            // tracking number, so neither can be assumed present — say so rather than "null".
            StringBuilder info = new StringBuilder();
            boolean hasTracking = event.trackingNumber() != null && !event.trackingNumber().isBlank();
            if (event.carrier() != null && !event.carrier().isBlank()) {
                info.append(EmailTemplates.row("Versanddienstleister", event.carrier(), false));
            }
            info.append(EmailTemplates.row("Sendungsnummer",
                    hasTracking ? event.trackingNumber() : "Für dieses Paket liegt uns keine Nummer vor.", false));
            if (event.note() != null && !event.note().isBlank()) {
                info.append(EmailTemplates.row("Hinweis", event.note(), false));
            }

            String html = templates.render("shipping-confirmation", Map.of(
                    "orderNumber", event.orderNumber(),
                    "introHtml", intro,
                    "infoHtml", info.toString(),
                    "itemsHtml", items,
                    "moreParcelsHtml", event.moreToShip() ? MORE_PARCELS : ""));

            emailService.sendHtmlEmail(event.buyerEmail(), subject, html);

            log.info("Shipment confirmation email sent to {} for order {}", event.buyerEmail(), event.orderNumber());
        } catch (Exception ex) {
            // EMAIL_DELIVERY_FAILURE — stable marker for a log-based alert (e.g. CloudWatch Logs
            // metric filter). The shipment is already confirmed; only the buyer notification failed.
            log.error("EMAIL_DELIVERY_FAILURE type=shipment-confirmed order={} reason={}",
                    event.orderNumber(), ex.getMessage());
        }
    }
}
