package com.enunas.backend.order;

import com.enunas.backend.user.BestEffortMail;
import com.enunas.backend.brandpartner.BrandPartner;
import com.enunas.backend.brandpartner.BrandPartnerRepository;
import com.enunas.backend.media.storage.MediaUrlResolver;
import com.enunas.backend.payment.Payment;
import com.enunas.backend.payment.PaymentRepository;
import com.enunas.backend.shipping.FlatRateShippingCostService;
import com.enunas.backend.user.EmailService;
import com.enunas.backend.user.EmailTemplates;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.event.TransactionPhase;
import org.springframework.transaction.event.TransactionalEventListener;
import org.springframework.transaction.support.TransactionTemplate;

import java.math.BigDecimal;
import java.time.Duration;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;

/**
 * The mail that accepts the order and carries everything § 312f BGB asks for. It goes out once, after the
 * payment is confirmed ({@link OrderPaidEvent}). {@link Payment#isConfirmationMailDue} is what is still owed:
 * a mail lost in a crash or a long mail outage is sent again by {@link #sendOverdue}.
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class OrderConfirmationMail {

    static final List<String> ATTACHMENTS = List.of("AGB-Enunas.pdf", "Widerrufsbelehrung-Enunas.pdf");

    // Only the shop name here (owner, 27 December 2026); the full legal name is in the attached PDFs.
    private static final String SELLER = """
            Enunas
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
    private final PlatformTransactionManager transactionManager;

    /** The background attempts of {@link EmailService} are over long before. */
    private static final Duration OVERDUE_AFTER = Duration.ofMinutes(30);
    /** By the terms (§ 2) the customer is no longer bound after that. Each failed run leaves its marker in the log. */
    private static final Duration GIVE_UP_AFTER = Duration.ofHours(24);

    private record Mail(String orderNumber, String to, String html) {}

    @TransactionalEventListener(phase = TransactionPhase.AFTER_COMMIT)
    public void onOrderPaid(OrderPaidEvent event) {
        send(event.orderId());
    }

    /** Hourly, only in the daytime like the founder note: at night the database may sleep. */
    @Scheduled(cron = "0 20 9-19 * * *", zone = "Europe/Berlin")
    public void sendOverdue() {
        LocalDateTime now = LocalDateTime.now();
        paymentRepository.findOrdersMissingTheConfirmationMail(OrderStatus.PAID_ORDER_STATUSES,
                now.minus(GIVE_UP_AFTER), now.minus(OVERDUE_AFTER)).forEach(this::send);
    }

    /** Never throws: the payment is booked already. */
    private void send(Long orderId) {
        BestEffortMail.send(log, "order-confirmation", "order=" + orderId + " (id)", () -> {
            // A new transaction: after a commit the old one is still bound to the thread. And not @Transactional:
            // a failing query would then throw at the commit, outside the try/catch.
            TransactionTemplate transaction = new TransactionTemplate(transactionManager);
            transaction.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRES_NEW);
            Mail mail = transaction.execute(status -> build(orderId));
            if (mail == null) return;
            emailService.sendHtmlEmailReliably("order-confirmation", mail.orderNumber(), mail.to(),
                    "Bestellbestätigung " + mail.orderNumber(), mail.html(), ATTACHMENTS,
                    () -> paymentRepository.confirmationMailSent(orderId));
        });
    }

    /** Null when the mail is not owed (order from before V69) or the order is cancelled already. */
    private Mail build(Long orderId) {
        Payment payment = paymentRepository.findByOrderId(orderId).orElseThrow();
        if (!payment.isConfirmationMailDue()) return null;
        Order order = orderRepository.findById(orderId).orElseThrow();
        if (order.getStatus() == OrderStatus.CANCELLED) return null;
        String html = templates.render("order-confirmation", Map.of(
                "orderNumber", order.getOrderNumber(),
                "date", EmailTemplates.date(order.getCreatedAt()),
                "itemsHtml", order.getItems().stream().map(this::itemRow).collect(Collectors.joining()),
                "summaryHtml", summary(order),
                "extraHtml", shippingPerBrand(orderId)
                        + EmailTemplates.block("Lieferadresse", address(order.getShippingAddress()))
                        + EmailTemplates.block("Zahlungsart", paymentMethod(payment.getPaymentMethod()))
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

    /** Mollie's method id, or our own button when Mollie named none. */
    private static String paymentMethod(String method) {
        return switch (String.valueOf(method)) {
            case "creditcard" -> "Kreditkarte";
            case "applepay", "APPLE_PAY" -> "Apple Pay";
            case "paypal", "PAYPAL" -> "PayPal";
            case "klarna", "klarnapaylater", "klarnapaynow", "klarnasliceit" -> "Klarna";
            case "paybybank" -> "Pay by Bank";
            case "banktransfer" -> "Überweisung";
            default -> "Online-Zahlung";
        };
    }
}
