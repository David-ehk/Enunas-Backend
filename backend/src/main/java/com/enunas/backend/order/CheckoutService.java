package com.enunas.backend.order;

import com.enunas.backend.order.dto.CreateOrderDto;
import com.enunas.backend.order.dto.OrderPreviewResponseDto;
import com.enunas.backend.order.dto.OrderResponseDto;
import com.enunas.backend.order.dto.ShippingAddressDto;
import com.enunas.backend.order.dto.ShippingSnapshotDto;
import com.enunas.backend.exception.PaymentDeclinedException;
import com.enunas.backend.exception.PaymentException;
import com.enunas.backend.exception.PaymentRejectedException;
import com.enunas.backend.exception.PaymentUnclearException;
import com.enunas.backend.exception.TotalChangedException;
import com.enunas.backend.media.storage.MediaUrlResolver;
import com.enunas.backend.payment.CheckoutPaymentMethod;
import com.enunas.backend.payment.CreatePaymentCommand;
import com.enunas.backend.payment.Payment;
import com.enunas.backend.payment.PaymentProvider;
import com.enunas.backend.payment.PaymentRepository;
import com.enunas.backend.payment.PaymentResult;
import com.enunas.backend.payment.PaymentStatus;
import com.enunas.backend.discount.DiscountService;
import com.enunas.backend.user.User;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionTemplate;

import java.util.List;

/**
 * Checkout: places an order and opens its payment, or quotes the same cart without persisting it.
 * What happens to an order after that lives in {@link OrderService}.
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class CheckoutService {

    private final OrderRepository orderRepository;
    private final OrderItemRepository orderItemRepository;
    private final PaymentRepository paymentRepository;
    private final PaymentProvider paymentProvider;
    private final DiscountService discountService;
    private final OrderShippingSnapshotRepository orderShippingSnapshotRepository;
    private final TransactionTemplate transactionTemplate;
    private final OrderLock orderLock;
    private final MediaUrlResolver mediaUrlResolver;
    private final OrderExpiryScheduler orderExpiryScheduler;
    private final CheckoutPricing checkoutPricing;
    private final OrderLinks orderLinks;
    private final OrderConfirmationMail orderConfirmationMail;

    /**
     * Places an order and opens a payment for it, in three steps with a hard rule between them:
     * <b>our database is always ahead of the provider</b>.
     *
     * <ol>
     *   <li>Everything that touches our own tables — pricing, the discount-usage reservation, the
     *       order, its items, its shipping snapshots and a PENDING payment row — in one
     *       transaction that COMMITS before anything leaves the process.</li>
     *   <li>The Mollie call, holding no transaction and no database connection.</li>
     *   <li>A second, single-row transaction attaching the provider's payment id.</li>
     * </ol>
     *
     * <p>This method is deliberately NOT {@code @Transactional}. It used to be, and that was the
     * bug: the Mollie call sat inside the same transaction as every write above it, so any failure
     * after it — the payment-row insert, a constraint, a connection drop at commit — rolled the
     * order away and left a live payment at Mollie belonging to an order that no longer existed,
     * recoverable only by hand. Committing first inverts the failure: a payment can no longer
     * outlive its order, because the order is already durable when the payment is created.
     *
     * <p>What each step now costs when it fails:
     * <ul>
     *   <li><b>Step 1</b> — nothing external has happened. The transaction rolls back whole,
     *       including the discount usage it reserved. Unchanged from before.</li>
     *   <li><b>Step 2</b> — no Mollie payment exists (or one does, and we never learned its id,
     *       which for an unpaid payment is the same thing: it expires there untouched). The order
     *       stays PENDING and {@link OrderExpiryService} cancels it within 30 minutes, releasing
     *       the discount usage on the way out. Deliberately NOT cancelled inline here: if the call
     *       actually reached Mollie and only the response was lost, destroying our side of it
     *       immediately is the one move that could still strand a real payment.
     *       <br><b>Apple Pay differs</b>, because the card is charged during this call. A decline is
     *       definite: nothing was charged, and the order is cancelled inline
     *       ({@code cancelDeclinedOrder}). An unclear failure (timeout, 5xx) may have charged the
     *       card without us learning the id. The order number travels with the payment, so its paid
     *       webhook still finds the order: PAID, or refunded automatically if it expired first. The
     *       APPLE_PAY_AMBIGUOUS log marker stays for the case that no webhook gets through.</li>
     *   <li><b>Step 3</b> — a Mollie payment exists whose id we could not store. This method
     *       throws, so a hosted checkout URL never reaches the customer and the payment expires at
     *       Mollie. An Apple Pay card may already be charged: the paid webhook then links it by
     *       order number. The PAYMENT_LINK_FAILURE log below carries the order number and payment
     *       id for linking by hand.</li>
     * </ul>
     */
    @PreAuthorize("hasRole('CUSTOMER')")
    public OrderResponseDto createOrder(CreateOrderDto dto, User buyer) {
        PendingOrder pending = transactionTemplate.execute(status -> persistPendingOrder(dto, buyer));

        Order saved = pending.order();
        PaymentResult paymentResult;
        try {
            paymentResult = paymentProvider.createPayment(new CreatePaymentCommand(
                    saved.getTotal(),
                    saved.getCurrency(),
                    "Enunas order " + saved.getOrderNumber(),
                    orderLinks.confirmationPage(saved),
                    dto.getPaymentMethod(),
                    dto.getApplePayPaymentToken(),
                    saved.getOrderNumber()));
        } catch (PaymentDeclinedException e) {
            cancelDeclinedOrder(saved, pending.paymentId());
            throw e;
        } catch (Exception e) {
            // Apple Pay may already be charged with no id known: stable marker for a log-based alert.
            // Not for a 4xx answer (PaymentRejectedException): then nothing was created at Mollie.
            boolean maybeCharged = dto.getPaymentMethod() == CheckoutPaymentMethod.APPLE_PAY
                    && !(e instanceof PaymentRejectedException);
            if (maybeCharged) {
                log.error("APPLE_PAY_AMBIGUOUS order={} reason={}", saved.getOrderNumber(), e.getMessage());
            }
            log.error("Payment creation failed for order {} (left PENDING for the expiry job): {}",
                    saved.getOrderNumber(), e.getMessage());
            throw paymentFailure(maybeCharged, e);
        }

        boolean linked;
        try {
            linked = attachProviderPayment(pending.paymentId(), paymentResult.paymentId());
        } catch (Exception e) {
            // PAYMENT_LINK_FAILURE — stable marker for a log-based alert, same convention as
            // EMAIL_DELIVERY_FAILURE. Everything needed to link the two by hand is on this line.
            log.error("PAYMENT_LINK_FAILURE order={} paymentId={} reason={}",
                    saved.getOrderNumber(), paymentResult.paymentId(), e.getMessage());
            throw paymentFailure(dto.getPaymentMethod() == CheckoutPaymentMethod.APPLE_PAY, e);
        }
        if (linked) {
            orderConfirmationMail.send(saved.getId());
        }

        log.info("Order created: {} for buyer: {} (brands: {}, paymentId: {})",
                saved.getOrderNumber(), buyer.getEmail(), pending.shippingSnapshots().size(),
                paymentResult.paymentId());

        return OrderResponseDto.from(saved, paymentResult.checkoutUrl(), mediaUrlResolver)
                .toBuilder()
                .shippingSnapshots(ShippingSnapshotDto.listFrom(saved, pending.shippingSnapshots()))
                // Straight off the just-created payment; no lookup needed on this path.
                .molliePaymentId(paymentResult.paymentId())
                .build();
    }

    private static PaymentException paymentFailure(boolean maybeCharged, Exception cause) {
        return maybeCharged
                ? new PaymentUnclearException(cause)
                : new PaymentException("Could not initiate payment. Please try again.", cause);
    }

    /**
     * A definitive decline (not an ambiguous timeout): nothing can still be paid, so cancel the order
     * and free its discount now instead of waiting for expiry. No stock was reserved (stock is
     * decremented at PAID). An order that is no longer PENDING is left alone. Never throws: the
     * client must still get PAYMENT_DECLINED, and expiry cleans the order up later.
     */
    private void cancelDeclinedOrder(Order order, Long paymentId) {
        try {
            transactionTemplate.executeWithoutResult(status -> {
                Order locked = orderLock.lockFresh(order.getId());
                if (locked.getStatus() != OrderStatus.PENDING) return;
                // Loaded after the lock: lockFresh clears the session.
                paymentRepository.findById(paymentId).ifPresent(p -> p.setStatus(PaymentStatus.FAILED));
                locked.setStatus(OrderStatus.CANCELLED);
                locked.prependCancellationNote("Apple Pay payment declined.");
                discountService.releaseUsageOnce(locked);
            });
        } catch (Exception e) {
            log.error("Could not cancel declined order {}: {}", order.getOrderNumber(), e.getMessage());
        }
    }

    /** What step 1 of {@link #createOrder} leaves committed, carried into steps 2 and 3. */
    private record PendingOrder(Order order, List<OrderShippingSnapshot> shippingSnapshots, Long paymentId) {}

    /**
     * Step 1 of {@link #createOrder}: every write this order needs on our side, including the
     * payment row, which is inserted PENDING with no transaction id because there is nothing to
     * put there yet — step 3 fills it in. Runs inside the caller's {@code transactionTemplate}
     * rather than carrying its own {@code @Transactional}, since a self-call could not be
     * intercepted by the proxy anyway.
     */
    private PendingOrder persistPendingOrder(CreateOrderDto dto, User buyer) {
        OrderPricingDraft draft = checkoutPricing.buildPricingDraft(dto, buyer, true);

        ShippingAddressDto resolvedAddress = draft.resolvedAddress();
        ShippingAddress address = ShippingAddress.builder()
                .firstName(resolvedAddress.getFirstName())
                .lastName(resolvedAddress.getLastName())
                .street(resolvedAddress.getStreet())
                .houseNumber(resolvedAddress.getHouseNumber())
                .addressLine2(resolvedAddress.getAddressLine2())
                .city(resolvedAddress.getCity())
                .postalCode(resolvedAddress.getPostalCode())
                .country(resolvedAddress.getCountry())
                .phone(resolvedAddress.getPhone())
                .build();

        Order.OrderBuilder orderBuilder = Order.builder()
                .orderNumber(generateOrderNumber())
                .buyer(buyer)
                .status(OrderStatus.PENDING)
                .shippingAddress(address)
                .subtotal(draft.subtotal())
                .shippingTotal(draft.shippingTotal())
                .currency(draft.currency())
                .notes(dto.getNotes());

        if (draft.discount() != null) {
            orderBuilder
                    .discountCode(draft.discount().code().getCode())
                    .discountType(draft.discount().type())
                    .discountPercent(draft.discount().percent());
        }
        // One rule for both discount sources (a code or an upsell offer, never both): the NET
        // absorption totals are the sums of the per-line shares already in the money snapshots.
        if (draft.discount() != null || draft.upsellOfferId() != null) {
            orderBuilder
                    .upsellOfferId(draft.upsellOfferId())
                    .discountAmount(draft.discountAmount())
                    .platformDiscountAmount(OrderItem.sum(draft.orderItems(), OrderItem::getPlatformDiscountShare))
                    .brandDiscountAmount(OrderItem.sum(draft.orderItems(), OrderItem::getBrandDiscountShare));
        }

        Order order = orderBuilder.build();
        // total = subtotal - discountAmount + shippingTotal. This is what Mollie charges and the
        // webhook verifies — see Order.computeTotal().
        order.setTotal(order.computeTotal());
        if (dto.getExpectedTotal() != null && dto.getExpectedTotal().compareTo(order.getTotal()) != 0) {
            throw new TotalChangedException();
        }

        Order saved = orderRepository.save(order);
        orderExpiryScheduler.orderCreated();
        draft.orderItems().forEach(saved::addItem);
        orderItemRepository.saveAll(draft.orderItems());

        List<OrderShippingSnapshot> snapshots = draft.shippingLines().stream()
                .map(line -> OrderShippingSnapshot.builder()
                        .orderId(saved.getId())
                        .brandPartnerId(line.brandId())
                        .amount(line.result().amount())
                        .currency(line.result().currency())
                        .calculationMethod(line.result().method())
                        .ruleVersion(line.result().ruleVersion())
                        .brandShippingProfileId(line.result().brandShippingProfileId())
                        .build())
                .toList();
        orderShippingSnapshotRepository.saveAll(snapshots);

        Payment payment = paymentRepository.save(Payment.builder()
                .order(saved)
                .amount(saved.getTotal())
                .currency(saved.getCurrency())
                .paymentMethod(dto.getPaymentMethod().name())
                .build());

        return new PendingOrder(saved, snapshots, payment.getId());
    }

    /**
     * Step 3 of {@link #createOrder}: links the committed payment row to the provider's payment.
     * This id is the ONLY thing {@link com.enunas.backend.payment.MollieWebhookController} has to
     * find the order by directly, so it is written in its own short transaction immediately after
     * the call returns. The webhook may have stored it already (found by order number): finding the
     * same id is success.
     *
     * @return true when this call stored the id, false when the webhook had stored the same one
     */
    private boolean attachProviderPayment(Long paymentId, String providerPaymentId) {
        if (paymentRepository.attachTransactionId(paymentId, providerPaymentId) == 1) return true;
        if (paymentRepository.findByTransactionId(providerPaymentId)
                .filter(p -> p.getId().equals(paymentId)).isEmpty()) {
            throw new IllegalStateException("Payment row " + paymentId + " is missing or has another id");
        }
        return false;
    }

    @PreAuthorize("hasRole('CUSTOMER')")
    @Transactional(readOnly = true)
    public OrderPreviewResponseDto previewOrder(CreateOrderDto dto, User buyer) {
        return OrderPreviewResponseDto.from(checkoutPricing.buildPricingDraft(dto, buyer, false));
    }

    private String generateOrderNumber() {
        return OrderNumbers.generate("ENS", c -> orderRepository.findByOrderNumber(c).isPresent());
    }
}
