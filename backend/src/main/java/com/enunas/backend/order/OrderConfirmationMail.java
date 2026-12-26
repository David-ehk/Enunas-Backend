package com.enunas.backend.order;

import com.enunas.backend.brandpartner.BrandPartner;
import com.enunas.backend.brandpartner.BrandPartnerRepository;
import com.enunas.backend.media.storage.MediaUrlResolver;
import com.enunas.backend.payment.CheckoutPaymentMethod;
import com.enunas.backend.payment.PaymentRepository;
import com.enunas.backend.shipping.FlatRateShippingCostService;
import com.enunas.backend.user.EmailService;
import com.enunas.backend.user.EmailTemplates;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;
import org.springframework.transaction.support.TransactionTemplate;

import java.math.BigDecimal;
import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;

/**
 * The mail that accepts the order and carries everything § 312f BGB asks for. It goes out before the
 * payment is confirmed, so it must not say anything that a failed payment would make untrue.
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class OrderConfirmationMail {

    static final List<String> ATTACHMENTS = List.of("AGB-Enunas.pdf", "Widerrufsbelehrung-Enunas.pdf");

    private static final String SELLER = """
            David Emmanuel Hod Konan
            Einzelunternehmen „Enunas“
            Appenzellerstr. 113
            81475 München
            Telefon: +49 176 40484134
            E-Mail: info@enunas.com""";

    private final OrderRepository orderRepository;
    private final PaymentRepository paymentRepository;
    private final OrderShippingSnapshotRepository orderShippingSnapshotRepository;
    private final BrandPartnerRepository brandPartnerRepository;
    private final FlatRateShippingCostService shippingCostService;
    private final MediaUrlResolver mediaUrlResolver;
    private final EmailTemplates templates;
    private final EmailService emailService;
    // Not @Transactional on send: a failing query would then throw at the commit, outside the try/catch.
    private final TransactionTemplate transactionTemplate;

    private record Mail(String orderNumber, String to, String html) {}

    /** For the one caller whose attachTransactionId returned 1. Never throws. */
    public void send(Long orderId) {
        try {
            Mail mail = transactionTemplate.execute(status -> build(orderId));
            if (mail == null) return;
            emailService.sendHtmlEmailReliably("order-confirmation", mail.orderNumber(), mail.to(),
                    "Bestellbestätigung " + mail.orderNumber(), mail.html(), ATTACHMENTS);
        } catch (Exception e) {
            // EMAIL_DELIVERY_FAILURE — stable marker for a log-based alert.
            log.error("EMAIL_DELIVERY_FAILURE type=order-confirmation order={} (id) reason={}", orderId, e.getMessage());
        }
    }

    /** Null for an order that is cancelled already: it is not accepted any more. */
    private Mail build(Long orderId) {
        Order order = orderRepository.findById(orderId).orElseThrow();
        if (order.getStatus() == OrderStatus.CANCELLED) return null;
        String html = templates.render("order-confirmation", Map.of(
                "orderNumber", order.getOrderNumber(),
                "date", EmailTemplates.date(order.getCreatedAt()),
                "itemsHtml", order.getItems().stream().map(this::itemRow).collect(Collectors.joining()),
                "summaryHtml", summary(order),
                "extraHtml", shippingPerBrand(orderId)
                        + EmailTemplates.block("Lieferadresse", address(order.getShippingAddress()))
                        + EmailTemplates.block("Zahlungsart", paymentMethod(orderId))
                        + EmailTemplates.block("Verkäufer", SELLER)
                        + EmailTemplates.paragraph("Im Anhang findest du unsere AGB und die Widerrufsbelehrung"
                                + " mit dem Muster-Widerrufsformular.")
                        + EmailTemplates.paragraph("Gesetzliche Gewährleistung: mindestens 2 Jahre")));
        return new Mail(order.getOrderNumber(), order.getBuyer().getEmail(), html);
    }

    /** Material and delivery time in the words of the checkout (ItemFacts.tsx on the website). */
    private String itemRow(OrderItem item) {
        String material = item.getVariant().getProduct().getMaterial();
        Integer days = shippingCostService.publicTerms(item.getBrandId()).deliveryDays();
        return EmailTemplates.itemRow(
                (item.getQuantity() > 1 ? item.getQuantity() + "× " : "") + item.getProductSnapshotName(),
                item.getVariantSnapshotColor() + " · Größe " + item.getVariantSnapshotSize()
                        + " · Material: " + (material == null || material.isBlank() ? "keine Angabe der Marke" : material)
                        + " · Lieferzeit: " + (days == null ? "2–7 Werktage"
                                : "höchstens " + days + (days == 1 ? " Werktag" : " Werktage")),
                EmailTemplates.money(item.getLineTotal(), item.getOrder().getCurrency()),
                mediaUrlResolver.resolve(item.getVariantSnapshotImageKey()));
    }

    private static String summary(Order order) {
        String currency = order.getCurrency();
        BigDecimal discount = order.getDiscountAmount();
        return EmailTemplates.row("Zwischensumme", EmailTemplates.money(order.getSubtotal(), currency), false)
                + EmailTemplates.row("Versand", shippingCost(order.getShippingTotal(), currency), false)
                + (discount == null || discount.signum() <= 0 ? ""
                        : EmailTemplates.row("Rabatt", "−" + EmailTemplates.money(discount, currency), false))
                + EmailTemplates.row("Gesamt inkl. MwSt.", EmailTemplates.money(order.getTotal(), currency), true);
    }

    /** Only with more than one brand: the shipping of a single one is already in the summary. */
    private String shippingPerBrand(Long orderId) {
        List<OrderShippingSnapshot> snapshots = orderShippingSnapshotRepository.findByOrderIdOrderByIdAsc(orderId);
        if (snapshots.size() < 2) return "";
        Map<Long, String> brandNames = brandPartnerRepository
                .findAllById(snapshots.stream().map(OrderShippingSnapshot::getBrandPartnerId).toList()).stream()
                .collect(Collectors.toMap(BrandPartner::getId, BrandPartner::getBrandName));
        return EmailTemplates.table("Versand je Marke", snapshots.stream()
                .map(s -> EmailTemplates.row(brandNames.getOrDefault(s.getBrandPartnerId(), "Marke"),
                        shippingCost(s.getAmount(), s.getCurrency()), false))
                .collect(Collectors.joining()));
    }

    private static String shippingCost(BigDecimal amount, String currency) {
        return amount == null || amount.signum() == 0 ? "Kostenlos" : EmailTemplates.money(amount, currency);
    }

    private static String address(ShippingAddress a) {
        return a.getFirstName() + " " + a.getLastName() + "\n"
                + a.getStreet() + " " + a.getHouseNumber() + "\n"
                + (a.getAddressLine2() != null && !a.getAddressLine2().isBlank() ? a.getAddressLine2() + "\n" : "")
                + a.getPostalCode() + " " + a.getCity() + "\n"
                + a.getCountry();
    }

    private String paymentMethod(Long orderId) {
        String method = paymentRepository.findByOrderId(orderId).orElseThrow().getPaymentMethod();
        return switch (CheckoutPaymentMethod.valueOf(method)) {
            case APPLE_PAY -> "Apple Pay";
            case PAYPAL -> "PayPal";
            case HOSTED -> "Auswahl auf der Zahlungsseite";
        };
    }
}
