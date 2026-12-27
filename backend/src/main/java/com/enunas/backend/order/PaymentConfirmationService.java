package com.enunas.backend.order;

import java.util.function.BiConsumer;
import com.enunas.backend.payment.RefundClaims;
import com.enunas.backend.brandpartner.BrandPartner;
import com.enunas.backend.media.storage.MediaUrlResolver;
import com.enunas.backend.payment.CheckoutPaymentMethod;
import com.enunas.backend.payment.Payment;
import com.enunas.backend.payment.PaymentRepository;
import com.enunas.backend.payment.PaymentStatus;
import com.enunas.backend.payment.RefundExecutor;
import com.enunas.backend.payment.alert.PaymentAlertService;
import com.enunas.backend.product.productvariant.ProductVariantRepository;
import com.enunas.backend.ledger.LedgerService;
import com.enunas.backend.upsell.UpsellOfferService;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionTemplate;

import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.stream.Collectors;

/**
 * Money that arrived: confirms the order, or sends the money back when the order cannot be fulfilled.
 * No role check: called server-to-server after the amount was verified.
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class PaymentConfirmationService {

    private final OrderRepository orderRepository;
    private final ProductVariantRepository productVariantRepository;
    private final PaymentRepository paymentRepository;
    private final RefundExecutor refundExecutor;
    private final PaymentAlertService paymentAlertService;
    private final LedgerService ledgerService;
    private final ApplicationEventPublisher eventPublisher;
    private final OrderShippingSnapshotRepository orderShippingSnapshotRepository;
    private final TransactionTemplate transactionTemplate;
    private final OrderLock orderLock;
    private final MediaUrlResolver mediaUrlResolver;
    private final UpsellOfferService upsellOfferService;
    private final FounderNoteService founderNoteService;

    /** Leads an order's cancellation note while a captured payment still has to go back to the customer. */
    static final String REFUND_REQUIRED = "REFUND_REQUIRED";

    /** Replaces {@link #REFUND_REQUIRED} once the automatic refund has gone through at the provider. */
    static final String AUTO_REFUNDED = "AUTO_REFUNDED";

    /**
     * Applies a provider-verified "paid" to the order. Two outcomes:
     * <ul>
     *   <li>PENDING with stock for every line → PAID, ledger booked, customer and brands notified.</li>
     *   <li>Money captured for an order that will never be fulfilled — the order was already
     *       CANCELLED (auto-expired, customer finished paying at Mollie afterwards) or a line sold
     *       out in the meantime. The payment is recorded with its {@code paidAt}, the order is
     *       flagged {@link #REFUND_REQUIRED}, and the full amount is refunded automatically.</li>
     * </ul>
     *
     * <p>Deliberately not {@code @Transactional}: the refund is an outbound HTTP call to Mollie and
     * must run after the payment is committed, not inside a transaction holding the order lock —
     * same rule as the refund flow in ReturnRefundService. If the refund call fails, the committed
     * {@link #REFUND_REQUIRED} flag and a {@code PAID} payment on a {@code CANCELLED} order are what
     * an admin works from.
     */
    public PaymentConfirmation confirmPaymentByWebhook(Long orderId) {
        return confirmPaymentByWebhook(orderId, null);
    }

    /** @param method what the customer paid with, in Mollie's words; null when unknown */
    public PaymentConfirmation confirmPaymentByWebhook(Long orderId, String method) {
        PaymentConfirmation result = transactionTemplate.execute(status -> applyWebhookPayment(orderId, method));
        if (result == PaymentConfirmation.REFUND_REQUIRED) {
            refundPaymentForCancelledOrder(orderId);
        }
        return result;
    }

    private PaymentConfirmation applyWebhookPayment(Long orderId, String method) {
        // Pessimistic lock serializes concurrent duplicate webhooks: the second caller blocks here
        // until the first commits, then reads status = PAID and no-ops below. Without this, two
        // webhooks could both read PENDING and both book the ledger → double payout. It also
        // serializes against the expiry job's save (Order is @Version'd), so a webhook either sees
        // PENDING and wins, or sees the committed CANCELLED and takes the refund path.
        Order order = orderLock.lockFresh(orderId);
        OrderStatus current = order.getStatus();

        if (current == OrderStatus.PAID) return PaymentConfirmation.NOT_CONFIRMED; // idempotent

        if (current == OrderStatus.CANCELLED) {
            return recordPaymentForCancelledOrder(order);
        }

        if (current != OrderStatus.PENDING) {
            log.warn("Webhook: order {} in {} state, expected PENDING — ignoring", orderId, current);
            return PaymentConfirmation.NOT_CONFIRMED;
        }

        // Mark payment captured regardless of stock outcome — money was taken by Mollie.
        paymentRepository.findByOrderId(orderId).ifPresent(p -> {
            p.setStatus(PaymentStatus.PAID);
            p.setPaidAt(LocalDateTime.now());
            // Mollie may call a payment with our Apple Pay button a plain card payment.
            if (method != null && !CheckoutPaymentMethod.APPLE_PAY.name().equals(p.getPaymentMethod())) {
                p.setPaymentMethod(method);
            }
            paymentRepository.save(p);
        });

        // Try to decrement stock for every line item. Track successful decrements so we
        // can restore them if a later item runs out (race between order creation and this call).
        List<OrderItem> decremented = new ArrayList<>();
        OrderItem failedItem = null;

        for (OrderItem item : order.getItems()) {
            int updated = productVariantRepository.decrementStock(
                    item.getVariant().getId(), item.getQuantity());
            if (updated == 0) {
                failedItem = item;
                break;
            }
            decremented.add(item);
        }

        if (failedItem != null) {
            // Roll back stock for items we already decremented.
            for (OrderItem done : decremented) {
                productVariantRepository.restoreStock(done.getVariant().getId(), done.getQuantity());
            }
            // Cancel and refund — do NOT throw, so the webhook returns 200 and Mollie stops
            // retrying (this is a permanent stock-out, not a transient error).
            order.setStatus(OrderStatus.CANCELLED);
            order.prependCancellationNote(REFUND_REQUIRED + ": payment captured but variant "
                    + failedItem.getVariant().getId() + " sold out at confirmation time.");
            orderRepository.save(order);
            log.error("REFUND_REQUIRED: order {} — Mollie payment captured but variant {} out of stock."
                    + " Refunding automatically.", order.getOrderNumber(), failedItem.getVariant().getId());
            paymentRepository.findByOrderId(orderId).ifPresent(p -> claimLateRefund(order, p));
            publishLatePaymentRefund(order, "Ein Artikel war zum Zeitpunkt deiner Zahlung leider bereits ausverkauft.");
            return PaymentConfirmation.REFUND_REQUIRED;
        }

        order.setStatus(OrderStatus.PAID);
        orderRepository.save(order);
        if (order.getUpsellOfferId() != null) {
            upsellOfferService.markRedeemed(order.getUpsellOfferId(), order.getId());
        }

        List<OrderShippingSnapshot> shippingSnapshots =
                orderShippingSnapshotRepository.findByOrderIdOrderByIdAsc(order.getId());
        ledgerService.recordOrderPayment(order);
        ledgerService.recordShippingRevenue(order, shippingSnapshots);

        eventPublisher.publishEvent(new OrderPaidEvent(orderId));
        publishBrandNewOrderEvents(order);
        founderNoteService.schedule(order);

        log.info("Webhook: order {} PENDING → PAID", order.getOrderNumber());
        return PaymentConfirmation.CONFIRMED;
    }

    /**
     * A payment landed on an order that was already CANCELLED. The order stays cancelled — its
     * discount usage is already released, nothing was booked to the ledger and no stock was taken —
     * so only the payment itself is recorded, truthfully, with its {@code paidAt}.
     *
     * @return REFUND_REQUIRED the first time; NOT_CONFIRMED for a duplicate webhook whose payment is already
     *         recorded (PAID, or REFUNDED by an earlier run), so a retry can never refund twice.
     */
    private PaymentConfirmation recordPaymentForCancelledOrder(Order order) {
        Payment payment = paymentRepository.findByOrderId(order.getId()).orElse(null);
        if (payment == null) {
            log.error("REFUND_REQUIRED: order {} is CANCELLED and was just paid, but has no payment row"
                    + " — refund manually in Mollie.", order.getOrderNumber());
            return PaymentConfirmation.NOT_CONFIRMED;
        }
        if (payment.getStatus() == PaymentStatus.PAID || payment.getStatus() == PaymentStatus.REFUNDED) {
            log.info("Webhook: late payment for cancelled order {} already recorded ({}) — no-op",
                    order.getOrderNumber(), payment.getStatus());
            return PaymentConfirmation.NOT_CONFIRMED;
        }

        payment.setStatus(PaymentStatus.PAID);
        payment.setPaidAt(LocalDateTime.now());
        claimLateRefund(order, payment);

        order.prependCancellationNote(REFUND_REQUIRED + ": payment captured after the order was cancelled.");
        orderRepository.save(order);

        log.error("REFUND_REQUIRED: order {} — payment {} captured after the order was cancelled."
                + " Refunding automatically.", order.getOrderNumber(), payment.getTransactionId());
        publishLatePaymentRefund(order, "Die Bestellung war zu diesem Zeitpunkt bereits storniert.");
        return PaymentConfirmation.REFUND_REQUIRED;
    }

    /** Stored with the payment itself, so that a restart before the refund is noticed: {@link #settleLateRefund}. */
    private void claimLateRefund(Order order, Payment payment) {
        if (payment.getTransactionId() != null) {
            payment.setRefundClaimKey(PaymentAlertService.AUTO_REFUND_KEY + order.getOrderNumber());
        }
        paymentRepository.save(payment);
    }

    private void publishLatePaymentRefund(Order order, String reason) {
        eventPublisher.publishEvent(new LatePaymentRefundRequiredEvent(
                order.getBuyer().getEmail(), order.getOrderNumber(), order.getTotal(), order.getCurrency(), reason));
    }

    /**
     * Refunds the full captured amount of a cancelled order. Runs outside any transaction (see
     * {@link #confirmPaymentByWebhook}). A failed refund never throws, it alerts the admin: the webhook has already done its job, and a
     * failure here leaves the committed {@link #REFUND_REQUIRED} flag for an admin rather than
     * making Mollie retry a webhook that would — correctly — no-op on the recorded payment.
     */
    private void refundPaymentForCancelledOrder(Long orderId) {
        Payment payment = paymentRepository.findByOrderId(orderId).orElse(null);
        Order order = orderRepository.findById(orderId).orElse(null);
        if (payment == null || order == null
                || payment.getStatus() != PaymentStatus.PAID || payment.getTransactionId() == null
                || payment.getRefundClaimKey() == null) {
            log.error("REFUND_REQUIRED: order {} — automatic refund skipped, payment not refundable."
                    + " Refund manually in Mollie.", orderId);
            return;
        }

        String refundId = sendAutomaticRefund(order, payment);
        if (refundId == null) return;

        try {
            recordLateRefund(orderId, refundId);
        } catch (Exception e) {
            // The money has gone back — only our record of it failed. The claim stays: a repeated webhook
            // finds the refund at Mollie and records it. Never issue a second one.
            log.error("REFUND_RECORDING_FAILED: order {} — refund {} succeeded at the provider but was not"
                    + " recorded: {}", order.getOrderNumber(), refundId, e.getMessage());
        }
    }

    /**
     * A repeated webhook on a late refund whose claim is still open. A young one may be in flight: throws, so
     * that Mollie redelivers. A stuck one is looked up at Mollie and then recorded, or shown to the admin as
     * unclear. The refund is never sent a second time.
     */
    public void settleLateRefund(Long orderId) {
        Payment payment = paymentRepository.findByOrderId(orderId).orElseThrow();
        String claimKey = payment.getRefundClaimKey();
        if (claimKey == null) return;
        if (!RefundClaims.isStuck(payment.getPaidAt(), LocalDateTime.now())) {
            throw new IllegalStateException("automatic refund " + claimKey + " is not recorded yet");
        }
        paymentAlertService.findRefund(payment, claimKey).ifPresentOrElse(
                refundId -> recordLateRefund(orderId, refundId),
                () -> handLateRefundToAdmin(orderId, paymentAlertService::refundUnclear));
    }

    private void recordLateRefund(Long orderId, String refundId) {
        transactionTemplate.executeWithoutResult(status -> {
            Order order = orderLock.lockFresh(orderId);
            if (order.getRefundTransactionId() != null) return;   // a parallel webhook was faster
            Payment payment = paymentRepository.findByOrderId(orderId).orElseThrow();
            payment.setStatus(PaymentStatus.REFUNDED);
            payment.setRefundClaimKey(null);
            paymentRepository.save(payment);
            String note = order.getCancellationNote() == null ? AUTO_REFUNDED + " " + refundId
                    : order.getCancellationNote().replaceFirst(REFUND_REQUIRED, AUTO_REFUNDED + " " + refundId);
            order.setCancellationNote(Order.truncateCancellationNote(note));
            order.setRefundTransactionId(refundId);
            orderRepository.save(order);
            log.info("Webhook: order {} — captured payment {} refunded automatically (refund {})",
                    order.getOrderNumber(), payment.getTransactionId(), refundId);
        });
    }

    /** Closes the claim and writes the alert in one step, so that two callers never write two. */
    private void handLateRefundToAdmin(Long orderId, BiConsumer<Order, Payment> alert) {
        transactionTemplate.executeWithoutResult(status -> {
            Order order = orderLock.lockFresh(orderId);
            Payment payment = paymentRepository.findByOrderId(orderId).orElseThrow();
            if (payment.getRefundClaimKey() == null) return;
            payment.setRefundClaimKey(null);
            paymentRepository.save(payment);
            alert.accept(order, payment);
        });
    }

    /** The refund id, also when only Mollie's answer was lost. Null: the admin was alerted. */
    private String sendAutomaticRefund(Order order, Payment payment) {
        String claimKey = payment.getRefundClaimKey();
        RefundExecutor.Result result = refundExecutor.send(payment.getTransactionId(), payment.getAmount(),
                "Automatic refund: payment received for cancelled order " + order.getOrderNumber(),
                claimKey, claimKey, Map.of());
        return switch (result) {
            case RefundExecutor.Sent sent -> sent.refundId();
            case RefundExecutor.RetryLater later -> automaticRefundRefused(order, payment, later.cause());
            case RefundExecutor.Rejected rejected -> automaticRefundRefused(order, payment, rejected.cause());
            case RefundExecutor.Unknown unknown -> {
                log.error("REFUND_REQUIRED: order {} — outcome of the automatic refund of payment {} is unknown, asking Mollie: {}",
                        order.getOrderNumber(), payment.getTransactionId(), unknown.cause().getMessage());
                yield findLostRefund(order, payment, claimKey);
            }
        };
    }

    /** Nothing was created at Mollie, the admin refunds by hand. */
    private String automaticRefundRefused(Order order, Payment payment, RuntimeException cause) {
        log.error("REFUND_REQUIRED: order {} — automatic refund of payment {} FAILED, refund manually in Mollie: {}",
                order.getOrderNumber(), payment.getTransactionId(), cause.getMessage());
        handLateRefundToAdmin(order.getId(), paymentAlertService::refundRejected);
        return null;
    }

    private String findLostRefund(Order order, Payment payment, String claimKey) {
        try {
            Optional<String> found = paymentAlertService.findRefund(payment, claimKey);
            if (found.isPresent()) return found.get();
        } catch (RuntimeException e) {
            log.error("REFUND_CHECK_FAILED: payment {}: {}", payment.getTransactionId(), e.getMessage());
        }
        handLateRefundToAdmin(order.getId(), paymentAlertService::refundUnclear);
        return null;
    }

    /**
     * One heads-up per brand with its own lines and payout, for brands that have the notification
     * on. Published here (in the confirming transaction), sent AFTER_COMMIT by
     * {@link BrandNewOrderEmailListener}.
     */
    private void publishBrandNewOrderEvents(Order order) {
        ShippingAddress addr = order.getShippingAddress();
        String addressBlock = addr == null ? "" :
                addr.getFirstName() + " " + addr.getLastName() + "\n"
                + addr.getStreet() + " " + addr.getHouseNumber() + "\n"
                + (addr.getAddressLine2() != null && !addr.getAddressLine2().isBlank()
                        ? addr.getAddressLine2() + "\n" : "")
                + addr.getPostalCode() + " " + addr.getCity() + "\n"
                + addr.getCountry();

        Map<BrandPartner, List<OrderItem>> byBrand = order.getItems().stream()
                .collect(Collectors.groupingBy(i -> i.getVariant().getProduct().getBrand(),
                        LinkedHashMap::new, Collectors.toList()));
        byBrand.forEach((brand, items) -> {
            String to = brand.notificationEmail();
            if (!brand.isNotifyNewOrders() || to == null) {
                return;
            }
            eventPublisher.publishEvent(new BrandNewOrderEvent(
                    to, brand.getBrandName(), order.getOrderNumber(), order.getCreatedAt(),
                    items.stream().map(i -> new BrandNewOrderEvent.Line(
                            i.getProductSnapshotName(), i.getVariantSnapshotColor(), i.getVariantSnapshotSize(),
                            i.getVariantSnapshotSku(), i.getQuantity(), i.getCustomerGrossAfterDiscount(),
                            mediaUrlResolver.resolve(i.getVariantSnapshotImageKey()))).toList(),
                    OrderItem.sum(items, OrderItem::getCustomerGrossAfterDiscount),
                    OrderItem.sum(items, OrderItem::getCommissionGross),
                    OrderItem.sum(items, OrderItem::getBrandPayout),
                    order.getCurrency(), addressBlock));
        });
    }
}
