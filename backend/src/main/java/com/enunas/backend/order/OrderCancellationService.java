package com.enunas.backend.order;

import com.enunas.backend.payment.RefundClaims;
import com.enunas.backend.order.dto.CancelOrderDto;
import com.enunas.backend.order.dto.OrderResponseDto;
import com.enunas.backend.order.dto.ReconcileOrderCancelDto;
import com.enunas.backend.exception.PaymentException;
import com.enunas.backend.media.storage.MediaUrlResolver;
import com.enunas.backend.payment.Payment;
import com.enunas.backend.payment.PaymentProvider;
import com.enunas.backend.payment.PaymentRepository;
import com.enunas.backend.payment.PaymentStatus;
import com.enunas.backend.payment.RefundExecutor;
import com.enunas.backend.payment.RefundVerifier;
import com.enunas.backend.payment.alert.PaymentAlertService;
import com.enunas.backend.product.productvariant.ProductVariantRepository;
import com.enunas.backend.ledger.LedgerService;
import com.enunas.backend.discount.DiscountService;
import com.enunas.backend.user.User;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionTemplate;

import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.EnumSet;
import java.util.Map;
import java.util.Set;

/** Cancels a whole order and refunds it: claim, refund, finalize, and reconcile for a stuck claim. */
@Slf4j
@Service
@RequiredArgsConstructor
public class OrderCancellationService {

    private final OrderRepository orderRepository;
    private final ProductVariantRepository productVariantRepository;
    private final PaymentRepository paymentRepository;
    private final PaymentProvider paymentProvider;
    private final RefundExecutor refundExecutor;
    private final PaymentAlertService paymentAlertService;
    private final RefundGuard refundGuard;
    private final LedgerService ledgerService;
    private final DiscountService discountService;
    private final ApplicationEventPublisher eventPublisher;
    private final TransactionTemplate transactionTemplate;
    private final OrderLock orderLock;
    private final OrderShipmentRollup shipmentRollup;
    private final MediaUrlResolver mediaUrlResolver;
    private final OrderDtoMapper mapper;

    /**
     * Cancels an order and, when money was captured, refunds it at the provider first.
     *
     * <p>Claim, refund, finalize, like {@link OrderItemCancellationService}. Deliberately NOT
     * {@code @Transactional}: the Mollie call must not hold a pooled DB connection. The committed claim
     * stops every other refund of the order meanwhile. It goes away when Mollie refuses, and stays when the
     * result is unknown, until {@link #reconcileCancel}.
     */
    @PreAuthorize("hasRole('ADMIN')")
    public OrderResponseDto cancelOrder(Long orderId, CancelOrderDto dto, User admin) {
        refundGuard.askMollie(orderId);
        CancelPreflight pre = transactionTemplate.execute(s -> claimCancellation(orderId, dto, admin));
        String refundId = pre.wasPaid() ? refundCancellation(orderId, pre) : null;
        CancelOutcome outcome;
        try {
            outcome = transactionTemplate.execute(
                    s -> persistCancellation(orderId, dto, admin.getEmail(), pre.wasPaid(), refundId));
        } catch (RuntimeException e) {
            if (refundId != null) {
                log.error("CANCEL_RECORDING_FAILED: order {} — refund {} succeeded at the provider but was not "
                        + "recorded; reconcile with RECORD and this refund id: {}", pre.orderNumber(), refundId, e.getMessage());
            }
            throw e;
        }
        return finishCancellation(orderId, refundId, outcome);
    }

    private String refundCancellation(Long orderId, CancelPreflight pre) {
        RefundExecutor.Result result = refundExecutor.send(pre.transactionId(), pre.amount(),
                "Admin cancellation of order " + pre.orderNumber(), pre.claimKey(), pre.claimKey(), Map.of());
        return switch (result) {
            case RefundExecutor.Sent sent -> sent.refundId();
            case RefundExecutor.RetryLater later -> throw cancellationRefused(orderId, pre, later.cause());
            case RefundExecutor.Rejected rejected -> throw cancellationRefused(orderId, pre, rejected.cause());
            case RefundExecutor.Unknown unknown -> {
                log.error("CANCEL_AMBIGUOUS: order {} — refund outcome unknown, order NOT cancelled: {}",
                        pre.orderNumber(), unknown.cause().getMessage());
                throw new PaymentException("Das Ergebnis der Erstattung ist unklar. Die Bestellung ist noch nicht storniert. "
                        + "Bitte in Mollie prüfen, ob das Geld zurückgegangen ist, und nach "
                        + RefundClaims.STUCK_AFTER.toMinutes() + " Minuten die Stornierung klären", unknown.cause());
            }
        };
    }

    /** Mollie created nothing (a refusal or a rate limit): releases the claim. */
    private PaymentException cancellationRefused(Long orderId, CancelPreflight pre, RuntimeException cause) {
        log.error("Admin cancel: refund REJECTED for order {} — order NOT cancelled: {}",
                pre.orderNumber(), cause.getMessage());
        try {
            transactionTemplate.executeWithoutResult(s -> releaseCancellation(orderLock.lockFresh(orderId)));
        } catch (RuntimeException releaseFailure) {
            log.error("CANCEL_RELEASE_FAILED: order {} — reconcile it with RELEASE: {}",
                    pre.orderNumber(), releaseFailure.getMessage());
        }
        return new PaymentException("Refund failed at the payment provider — the order was NOT "
                + "cancelled. Please retry: " + cause.getMessage(), cause);
    }

    /**
     * Closes a stuck claim by an admin's explicit decision. RECORD finishes the cancellation with the refund
     * found at Mollie, RELEASE undoes the claim once Mollie confirmed that no refund exists.
     */
    @PreAuthorize("hasRole('ADMIN')")
    public OrderResponseDto reconcileCancel(Long orderId, ReconcileOrderCancelDto dto, User admin) {
        boolean record = dto.action() == ReconcileOrderCancelDto.Action.RECORD;
        RefundVerifier.requireRefundId(record, dto.refundId());
        // ask Mollie outside the transaction, then re-check the claim under the lock
        CancelPreflight claim = transactionTemplate.execute(s -> {
            Order order = lockStuckCancel(orderId);
            return paidPreflight(order, paymentRepository.findByOrderId(orderId).orElseThrow());
        });
        RefundVerifier.check(paymentProvider, record, claim.transactionId(), claim.amount(), claim.claimKey(),
                dto.refundId());
        CancelOutcome outcome;
        if (record) {
            outcome = transactionTemplate.execute(s -> {
                Order order = lockStuckCancel(orderId);
                if (ledgerService.isRefundAlreadyRecorded(dto.refundId())) {
                    throw new IllegalStateException("Refund id " + dto.refundId() + " is already recorded against a "
                            + "different cancellation or return.");
                }
                CancelOrderDto decision = new CancelOrderDto();
                decision.setReason(order.getCancellationReason());
                decision.setNote(order.getCancellationNote());
                return persistCancellation(orderId, decision, order.getCancelledByAdminEmail(), true, dto.refundId());
            });
        } else {
            outcome = transactionTemplate.execute(s -> {
                Order order = releaseCancellation(lockStuckCancel(orderId));
                return CancelOutcome.done(mapper.withPaymentId(OrderResponseDto.from(order, mediaUrlResolver), orderId));
            });
        }
        log.warn("CANCEL_RECONCILED: admin {} {} order {}{}", admin.getEmail(), dto.action(), claim.orderNumber(),
                record ? " with refund " + dto.refundId() : "");
        return finishCancellation(orderId, record ? dto.refundId() : null, outcome);
    }

    private Order lockStuckCancel(Long orderId) {
        Order order = orderLock.lockFresh(orderId);
        if (!order.isCancelClaimStuck(LocalDateTime.now())) {
            throw new IllegalStateException("Für diese Bestellung gibt es keine Stornierung zu klären, oder sie läuft noch. "
                    + "Das geht erst nach " + RefundClaims.STUCK_AFTER.toMinutes() + " Minuten");
        }
        return order;
    }

    private Order releaseCancellation(Order order) {
        order.releaseCancellationClaim();
        return orderRepository.save(order);
    }

    /** After the commit: a refund that is already dead at Mollie alerts the admin, even if no webhook follows. */
    private OrderResponseDto finishCancellation(Long orderId, String refundId, CancelOutcome outcome) {
        if (refundId != null) {
            try {
                paymentRepository.findByOrderId(orderId).ifPresent(paymentAlertService::detectFailedRefunds);
            } catch (RuntimeException e) {   // the cancellation itself is done
                log.error("CANCEL_REFUND_CHECK_FAILED: order {} refund {}: {}", orderId, refundId, e.getMessage());
            }
        }
        if (outcome.blockedMessage() != null) {
            // Thrown only AFTER the transaction has committed. Throwing inside it would roll back the
            // very refund record persistCancellation may just have written — forgetting money already returned.
            throw new IllegalStateException(outcome.blockedMessage());
        }
        return outcome.response();
    }

    /** Phase 3's result: either the cancelled order, or a blocked-message (order NOT cancelled). */
    private record CancelOutcome(OrderResponseDto response, String blockedMessage) {
        static CancelOutcome done(OrderResponseDto response) { return new CancelOutcome(response, null); }
        static CancelOutcome blocked(String message) { return new CancelOutcome(null, message); }
    }

    /** What phase 1 establishes, carried into phases 2 and 3. */
    private record CancelPreflight(String orderNumber, boolean wasPaid, String transactionId, BigDecimal amount,
                                   String claimKey) {}

    private static CancelPreflight paidPreflight(Order order, Payment payment) {
        return new CancelPreflight(order.getOrderNumber(), true, payment.getTransactionId(), payment.getAmount(),
                order.getCancelClaimKey());
    }

    private static final Set<OrderStatus> CANCELLABLE = EnumSet.of(
            OrderStatus.PENDING, OrderStatus.PAID, OrderStatus.SHIPPING_PROBLEM,
            OrderStatus.AWAITING_ADMIN, OrderStatus.MANUAL_REVIEW);

    private static final String ITEMS_ALREADY_CANCELLED =
            "Einzelne Artikel sind schon storniert. Bitte die übrigen einzeln stornieren";

    /** Checks everything under the order's lock and, when money has to go back, stores the claim. */
    private CancelPreflight claimCancellation(Long orderId, CancelOrderDto dto, User admin) {
        Order order = orderLock.lockFresh(orderId);
        if (!CANCELLABLE.contains(order.getStatus())) {
            throw new IllegalStateException("Order " + order.getOrderNumber() + " cannot be cancelled from "
                    + order.getStatus() + ".");
        }
        if (shipmentRollup.anyBrandHasShipped(order)) {
            throw new IllegalStateException("Order " + order.getOrderNumber() + " cannot be cancelled — at least "
                    + "one brand has already shipped. Use a return/refund instead.");
        }
        if (order.hasUnsettledCancellationClaim()) {
            throw new IllegalStateException("Order " + order.getOrderNumber()
                    + " has an item-level cancellation in progress — reconcile it before cancelling the whole order.");
        }
        if (order.getItems().stream().anyMatch(OrderItem::isCancelled)) {
            throw new IllegalStateException(ITEMS_ALREADY_CANCELLED);
        }
        Payment payment = paymentRepository.findByOrderId(orderId).orElse(null);
        boolean wasPaid = payment != null && payment.getStatus() == PaymentStatus.PAID && payment.getPaidAt() != null;
        if (payment != null && payment.getStatus() == PaymentStatus.REFUNDED) {
            throw new IllegalStateException("Order " + order.getOrderNumber() + " already has a refund — use the "
                    + "return/refund flow instead of cancelling.");
        }
        if (wasPaid && payment.getAmount().compareTo(order.getTotal()) != 0) {
            log.error("CANCEL_AMOUNT_MISMATCH: order {} total {} != captured payment {}",
                    order.getOrderNumber(), order.getTotal(), payment.getAmount());
            throw new IllegalStateException("Order " + order.getOrderNumber() + " has a captured amount that "
                    + "differs from its total — refusing to cancel; this needs a manual check.");
        }
        if (!wasPaid && order.getStatus() != OrderStatus.PENDING) {
            log.error("CANCEL_NO_CAPTURED_PAYMENT: order {} is {} but has no captured payment",
                    order.getOrderNumber(), order.getStatus());
            throw new IllegalStateException("Order " + order.getOrderNumber() + " is in status " + order.getStatus()
                    + " but has no captured payment — refusing to cancel; this needs a manual check.");
        }
        if (!wasPaid) return new CancelPreflight(order.getOrderNumber(), false, null, null, null);
        refundGuard.assertWithinPayment(order, payment, payment.getAmount(), BigDecimal.ZERO, null);
        order.claimCancellation(dto.getReason(), dto.getNote(), admin.getEmail(), LocalDateTime.now());
        orderRepository.save(order);
        return paidPreflight(order, payment);
    }

    /**
     * Shared exit of persistCancellation's races. If the refund already went out it is recorded (the
     * money is gone, so something must show it) and the rest is left to a human; either way the order
     * is NOT cancelled.
     */
    private CancelOutcome recordRefundAndBlock(Order order, String refundId, String tag, String logWhat,
                                               String logAdvice, String refundedReason, String plainReason) {
        if (refundId != null) {
            paymentRepository.findByOrderId(order.getId()).ifPresent(p -> {
                p.setStatus(PaymentStatus.REFUNDED);
                paymentRepository.save(p);
            });
            order.setRefundTransactionId(refundId);
            order.releaseCancellationClaim();
            orderRepository.save(order);
            log.error(tag + ": order {} " + logWhat + "; refund {} recorded, order NOT cancelled. " + logAdvice,
                    order.getOrderNumber(), refundId);
        }
        return CancelOutcome.blocked("Order " + order.getOrderNumber() + " " + (refundId != null
                ? refundedReason + ". The refund was issued and recorded; the order was NOT cancelled."
                : plainReason));
    }

    private CancelOutcome persistCancellation(Long orderId, CancelOrderDto dto, String adminEmail,
                                              boolean wasPaid, String refundId) {
        Order order = orderLock.lockFresh(orderId);

        // Phase 1 saw this order unpaid; a webhook may have captured payment since. Re-check under the
        // lock BEFORE any write, so throwing here is safe (nothing to roll back) and no paid order is
        // ever cancelled without its refund.
        if (!wasPaid) {
            boolean paidNow = paymentRepository.findByOrderId(orderId)
                    .map(p -> p.getStatus() == PaymentStatus.PAID && p.getPaidAt() != null).orElse(false);
            if (paidNow) {
                throw new IllegalStateException("A payment for order " + order.getOrderNumber() + " arrived while "
                        + "it was being cancelled — nothing was changed, please retry.");
            }
        }

        if (order.getStatus() == OrderStatus.CANCELLED) {
            throw new IllegalStateException("Order " + order.getOrderNumber() + " was already cancelled"
                    + (order.getRefundTransactionId() != null
                        ? " (refund " + order.getRefundTransactionId() + ")" : "") + ".");
        }
        if (!CANCELLABLE.contains(order.getStatus()) || shipmentRollup.anyBrandHasShipped(order)) {
            // A brand confirmed shipment while the refund was in flight (confirmShipment →
            // syncShipmentStatus rewrites the order status). The goods are gone, so do NOT cancel:
            // that would restore stock for a parcel in transit and claw back a delivered payout.
            return recordRefundAndBlock(order, refundId, "CANCEL_RACE_SHIPPED", "shipped during its refund",
                    "Customer holds goods and money — resolve manually.", "shipped while the refund was in flight",
                    "changed while it was being cancelled — nothing was changed.");
        }

        if (order.hasUnsettledCancellationClaim()) {
            // An item-level cancellation claim was opened while this whole-order cancel's refund was in
            // flight. Same shape as the shipped-race above; the item claim's own refund must not collide
            // with this one, so leave the rest to reconciliation.
            return recordRefundAndBlock(order, refundId, "CANCEL_RACE_ITEM_CLAIM",
                    "developed an item-level cancellation claim while its refund was in flight",
                    "Reconcile the claim before retrying.",
                    "developed an item-level cancellation claim while the refund was in flight",
                    "has an item-level cancellation in progress — reconcile it before cancelling the whole order.");
        }

        if (order.getItems().stream().anyMatch(OrderItem::isCancelled)) {
            return recordRefundAndBlock(order, refundId, "CANCEL_RACE_ITEM_CANCELLED",
                    "had an item cancelled while its refund was in flight", "Check in Mollie what went back.",
                    "had an item cancelled while the refund was in flight", "was not cancelled: " + ITEMS_ALREADY_CANCELLED);
        }

        order.claimCancellation(dto.getReason(), dto.getNote(), adminEmail, null);
        order.setRefundTransactionId(refundId);
        order.setStatus(OrderStatus.CANCELLED);

        BigDecimal refundedAmount = null;
        if (refundId != null) {
            Payment payment = paymentRepository.findByOrderId(orderId).orElseThrow();
            refundedAmount = payment.getAmount();
            restoreVariantStock(order);
            ledgerService.recordRefund(order, refundedAmount, refundId);
            payment.setStatus(PaymentStatus.REFUNDED);
            paymentRepository.save(payment);
        }
        orderRepository.save(order);
        discountService.releaseUsageOnce(order);

        eventPublisher.publishEvent(new OrderCancelledEvent(
                order.getBuyer().getEmail(), order.getOrderNumber(), dto.getReason(),
                refundedAmount, order.getCurrency()));

        log.info("Order {} cancelled by admin {} — reason: {}{}", order.getOrderNumber(), adminEmail,
                dto.getReason(), refundId != null ? ", refund " + refundId : "");
        return CancelOutcome.done(mapper.withPaymentId(OrderResponseDto.from(order, mediaUrlResolver), order.getId()));
    }

    private void restoreVariantStock(Order order) {
        for (OrderItem item : order.getItems()) {
            productVariantRepository.restoreStock(item.getVariant().getId(), item.getQuantity());
        }
    }
}
