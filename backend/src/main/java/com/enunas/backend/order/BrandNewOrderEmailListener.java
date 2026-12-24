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

/** Tells a brand partner about a new paid order to ship. Best-effort, like the customer mails. */
@Slf4j
@Component
@RequiredArgsConstructor
public class BrandNewOrderEmailListener {

    private final EmailService emailService;
    private final EmailTemplates templates;

    @TransactionalEventListener(phase = TransactionPhase.AFTER_COMMIT)
    public void onBrandNewOrder(BrandNewOrderEvent event) {
        try {
            String cur = event.currency();
            String items = event.lines().stream()
                    .map(l -> EmailTemplates.itemRow(l.productName(),
                            l.color() + " · Größe " + l.size() + " · Menge " + l.quantity() + " · Artikelnr. " + l.sku(),
                            EmailTemplates.money(l.lineTotal(), cur), l.imageUrl()))
                    .collect(Collectors.joining());

            String info = EmailTemplates.row("Bestellnummer", event.orderNumber(), false)
                    + EmailTemplates.row("Bestelldatum", EmailTemplates.date(event.orderedAt()), false)
                    + EmailTemplates.row("Verkaufspreis inkl. MwSt.", EmailTemplates.money(event.sales(), cur), false)
                    + EmailTemplates.row("Enunas-Provision inkl. MwSt.", "− " + EmailTemplates.money(event.commission(), cur), false)
                    + EmailTemplates.row("Deine Auszahlung", EmailTemplates.money(event.payout(), cur), true);

            String address = event.shippingAddressBlock() == null || event.shippingAddressBlock().isBlank() ? ""
                    : EmailTemplates.block("Lieferadresse", event.shippingAddressBlock());

            String html = templates.render("brand-new-order", Map.of(
                    "brandName", event.brandName(),
                    "orderNumber", event.orderNumber(),
                    "itemsHtml", items,
                    "infoHtml", info,
                    "addressHtml", address));

            emailService.sendHtmlEmail(event.to(), "Neue Bestellung " + event.orderNumber(), html);
            log.info("Brand new-order email sent to {} for order {}", event.to(), event.orderNumber());
        } catch (Exception ex) {
            // EMAIL_DELIVERY_FAILURE — stable marker for a log-based alert. The order is paid and
            // visible in the brand portal; only the heads-up mail failed.
            log.error("EMAIL_DELIVERY_FAILURE type=brand-new-order order={} reason={}",
                    event.orderNumber(), ex.getMessage());
        }
    }
}
