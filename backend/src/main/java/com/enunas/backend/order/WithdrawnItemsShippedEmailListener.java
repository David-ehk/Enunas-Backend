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

/** Tells the buyer to send back withdrawn items that were already on their way. AFTER_COMMIT, best-effort. */
@Slf4j
@Component
@RequiredArgsConstructor
public class WithdrawnItemsShippedEmailListener {

    private final EmailService emailService;

    private final EmailTemplates templates;

    @TransactionalEventListener(phase = TransactionPhase.AFTER_COMMIT)
    public void onWithdrawnItemsShipped(WithdrawnItemsShippedEvent event) {
        try {
            String items = event.items().stream()
                    .map(item -> EmailTemplates.itemRow(
                            (item.quantity() > 1 ? item.quantity() + "× " : "") + item.productName(),
                            item.color() + " · Größe " + item.size(), null, item.imageUrl()))
                    .collect(Collectors.joining());

            StringBuilder info = new StringBuilder();
            if (event.carrier() != null && !event.carrier().isBlank()) {
                info.append(EmailTemplates.row("Versanddienstleister", event.carrier(), false));
            }
            info.append(EmailTemplates.row("Sendungsnummer",
                    event.trackingNumber() != null && !event.trackingNumber().isBlank()
                            ? event.trackingNumber() : "Für dieses Paket liegt uns keine Nummer vor.", false));

            String address = event.returnAddress() != null
                    ? EmailTemplates.block("Rücksendeadresse", event.returnAddress())
                    : "<tr><td class=\"px\" style=\"padding:0 40px 28px\"><p style=\"margin:0;font-family:Arial,Helvetica,sans-serif;font-size:14px;line-height:21px;color:#2D2D2D\">"
                            + "Schreib uns an info@enunas.com, wir nennen dir die Rücksendeadresse.</p></td></tr>";

            String html = templates.render("withdrawal-shipped", Map.of(
                    "orderNumber", event.orderNumber(),
                    "brand", event.brandName() != null ? event.brandName() : "der Marke",
                    "infoHtml", info.toString(),
                    "itemsHtml", items,
                    "addressHtml", address));

            emailService.sendHtmlEmail(event.buyerEmail(),
                    "Dein Paket zu Bestellung " + event.orderNumber() + " war schon unterwegs", html);

            log.info("Withdrawn-items-shipped email sent to {} for order {}", event.buyerEmail(), event.orderNumber());
        } catch (Exception ex) {
            log.error("EMAIL_DELIVERY_FAILURE type=withdrawn-items-shipped order={} reason={}",
                    event.orderNumber(), ex.getMessage());
        }
    }
}
