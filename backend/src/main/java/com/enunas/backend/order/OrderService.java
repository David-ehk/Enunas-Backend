package com.enunas.backend.order;

import com.enunas.backend.brandpartner.BrandPartner;
import com.enunas.backend.exception.OrderNotFoundException;
import com.enunas.backend.order.dto.OrderResponseDto;
import com.enunas.backend.media.storage.MediaUrlResolver;
import com.enunas.backend.payment.PaymentRepository;
import com.enunas.backend.payment.PaymentStatus;
import com.enunas.backend.product.productvariant.ProductVariantRepository;
import com.enunas.backend.ledger.LedgerService;
import com.enunas.backend.user.User;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.LocalDateTime;
import java.util.List;

@Slf4j
@Service
@RequiredArgsConstructor
public class OrderService {

    private final OrderRepository orderRepository;
    private final ProductVariantRepository productVariantRepository;
    private final PaymentRepository paymentRepository;
    private final LedgerService ledgerService;
    private final OrderShippingSnapshotRepository orderShippingSnapshotRepository;
    private final OrderLock orderLock;
    private final OrderShipmentRollup shipmentRollup;
    private final MediaUrlResolver mediaUrlResolver;
    private final FounderNoteService founderNoteService;
    private final OrderDtoMapper mapper;
    private final ReturnService returnService;
    private final ShipmentService shipmentService;
    private final ApplicationEventPublisher eventPublisher;

    // ===== Customer =====

    @Transactional(readOnly = true)
    @PreAuthorize("hasRole('CUSTOMER')")
    public Page<OrderResponseDto> getMyOrders(User buyer, Pageable pageable) {
        Page<Order> page = orderRepository.findByBuyerOrderByCreatedAtDesc(buyer, pageable);
        OrderDtoMapper.OrderRelations relations = mapper.loadRelations(page.getContent());
        return page.map(order -> mapper.forCustomer(mapper.toDto(order, relations)));
    }

    @Transactional(readOnly = true)
    @PreAuthorize("hasRole('CUSTOMER')")
    public OrderResponseDto getMyOrderById(Long orderId, User buyer) {
        Order order = findById(orderId);
        assertOwnership(order, buyer);
        return mapper.forCustomer(mapper.toDto(order));
    }

    // ===== BrandPartner =====

    @Transactional(readOnly = true)
    @PreAuthorize("hasRole('BRAND_PARTNER')")
    public Page<OrderResponseDto> getMyBrandOrders(User brandPartner, Pageable pageable) {
        Page<Order> page = orderRepository.findByBrandPartnerCreatorId(brandPartner.getId(), pageable);
        OrderDtoMapper.OrderRelations relations = mapper.loadRelations(page.getContent());
        return page.map(order -> mapper.toBrandScopedDto(order, brandPartner, relations));
    }

    // ===== Admin: forward flow =====

    @Transactional(readOnly = true)
    @PreAuthorize("hasRole('ADMIN')")
    public Page<OrderResponseDto> getAllOrders(Pageable pageable) {
        Page<Order> page = orderRepository.findAllByOrderByCreatedAtDesc(pageable);
        OrderDtoMapper.OrderRelations relations = mapper.loadRelations(page.getContent());
        return page.map(order -> mapper.forAdmin(order, relations));
    }

    @Transactional(readOnly = true)
    @PreAuthorize("hasRole('ADMIN')")
    public Page<OrderResponseDto> getOrdersByStatus(OrderStatus status, Pageable pageable) {
        Page<Order> page = orderRepository.findByStatus(status, pageable);
        OrderDtoMapper.OrderRelations relations = mapper.loadRelations(page.getContent());
        return page.map(order -> mapper.forAdmin(order, relations));
    }

    /**
     * Admin-driven status transitions:
     * PENDING            → PAID
     * PAID               → SHIPPED (bulk fallback; BrandPartners normally ship individually via
     *                       confirmShipment, each producing their own PARTIALLY_SHIPPED → SHIPPED
     *                       progress — see OrderShipmentRollup#syncShipmentStatus)
     * PARTIALLY_SHIPPED  → SHIPPED (same bulk fallback, force the remaining brands' rows too)
     * SHIPPED            → DELIVERED
     * SHIPPING_PROBLEM   → AWAITING_ADMIN | MANUAL_REVIEW | PAID
     * AWAITING_ADMIN     → MANUAL_REVIEW | PAID
     * MANUAL_REVIEW      → PAID
     * CANCELLED is never a target here — use cancelOrder or cancelOrderItems.
     *
     * Note: SHIPPING_PROBLEM/AWAITING_ADMIN/MANUAL_REVIEW here are the admin's own deliberate,
     * order-wide escalation levers — distinct from a single brand's local shipping-problem report
     * (see reportShippingProblem), which never touches this field; it only ever moves the
     * per-brand OrderShipment.status and Order.isShippingProblem().
     */
    @PreAuthorize("hasRole('ADMIN')")
    @Transactional
    public OrderResponseDto updateOrderStatus(Long orderId, OrderStatus newStatus) {
        if (newStatus == OrderStatus.CANCELLED) {
            throw new IllegalArgumentException(
                    "Cancelling via updateOrderStatus is not supported — use cancelOrder or cancelOrderItems.");
        }
        Order order = orderLock.lockFresh(orderId);
        OrderStatus current = order.getStatus();

        // Idempotent: already in target state — return without side effects (CB-3).
        if (current == newStatus) {
            return mapper.withPaymentId(OrderResponseDto.from(order, mediaUrlResolver), order.getId());
        }

        validateForwardTransition(current, newStatus);

        // Decrement stock when payment is confirmed — stock is not held during PENDING.
        if (newStatus == OrderStatus.PAID && current == OrderStatus.PENDING) {
            for (OrderItem item : order.getItems()) {
                int updated = productVariantRepository.decrementStock(
                        item.getVariant().getId(), item.getQuantity());
                if (updated == 0) {
                    throw new IllegalStateException(
                            "Insufficient stock for variant " + item.getVariant().getId() +
                            " at payment confirmation — item may have sold out since order was placed.");
                }
            }
            // Sync payment record (CB-1).
            paymentRepository.findByOrderId(orderId).ifPresent(p -> {
                p.setStatus(PaymentStatus.PAID);
                p.setPaidAt(LocalDateTime.now());
                paymentRepository.save(p);
            });
        }

        // First (and only) time this order reaches DELIVERED — anchors the 14-day Widerruf window.
        if (newStatus == OrderStatus.DELIVERED && order.getDeliveredAt() == null) {
            order.setDeliveredAt(LocalDateTime.now());
        }

        // Admin's order-wide SHIPPED override — brands normally ship individually via
        // confirmShipment, each recording their own OrderShipment row. This bulk path bypasses
        // that, so backfill a SHIPPED row for every brand that hasn't recorded one, keeping the
        // per-brand shipments list consistent with the order-wide status this call just set.
        if (newStatus == OrderStatus.SHIPPED) {
            shipmentService.bulkMarkAllBrandsShipped(order);
        }

        order.setStatus(newStatus);

        // Coming back from an escalation, PAID means "return to the normal shipping flow", not
        // "forget what already shipped" — re-derive the honest rollup from the brand rows, which
        // escalation never touched. An order where one brand had shipped lands back on
        // PARTIALLY_SHIPPED, not flatly on PAID.
        if (newStatus == OrderStatus.PAID && isAdminEscalation(current)) {
            shipmentRollup.syncShipmentStatus(order);
        }

        log.info("Order {} status: {} → {}", order.getOrderNumber(), current, order.getStatus());
        Order saved = orderRepository.save(order);

        if (newStatus == OrderStatus.DELIVERED) returnService.openWithdrawalReturns(saved);

        // Record ledger entries for admin-forced payment confirmation.
        if (newStatus == OrderStatus.PAID && current == OrderStatus.PENDING) {
            ledgerService.recordOrderPayment(saved);
            ledgerService.recordShippingRevenue(saved,
                    orderShippingSnapshotRepository.findByOrderIdOrderByIdAsc(saved.getId()));
            eventPublisher.publishEvent(new OrderPaidEvent(orderId));
            founderNoteService.schedule(saved);
        }

        return mapper.withPaymentId(OrderResponseDto.from(saved, mediaUrlResolver), saved.getId());
    }

    // ===== Private helpers =====

    private void validateForwardTransition(OrderStatus from, OrderStatus to) {
        boolean valid = switch (from) {
            case PENDING            -> to == OrderStatus.PAID;
            case PAID               -> to == OrderStatus.SHIPPED || isAdminEscalation(to);
            // Once any brand has physically shipped, a blanket cancel+refund+stock-restore across
            // every brand isn't the right lever — a return/refund flow is. Escalation IS allowed, so
            // a mixed-state order (one brand shipped, another stuck) still has an admin exit.
            case PARTIALLY_SHIPPED  -> to == OrderStatus.SHIPPED || isAdminEscalation(to);
            case SHIPPED            -> to == OrderStatus.DELIVERED;
            case SHIPPING_PROBLEM, AWAITING_ADMIN, MANUAL_REVIEW ->
                    to == OrderStatus.AWAITING_ADMIN ||
                    to == OrderStatus.MANUAL_REVIEW  ||
                    to == OrderStatus.PAID;
            default -> false;
        };

        if (!valid) {
            throw new IllegalStateException("Invalid status transition: " + from + " → " + to);
        }
    }

    /**
     * The admin's deliberate order-wide escalation states. Reachable only through
     * {@link #updateOrderStatus} — a brand's own {@link ShipmentService#reportShippingProblem} never sets them
     * (that only marks the brand's own OrderShipment row plus the order-wide
     * {@code hasShippingProblem} visibility flag).
     *
     * Escalating does NOT touch any OrderShipment row: a brand that genuinely shipped keeps its
     * SHIPPED row, carrier and tracking number untouched — escalation pauses the order-level
     * rollup, it does not rewrite what physically happened. The way back is
     * {@code -> PAID}, which re-runs {@link OrderShipmentRollup#syncShipmentStatus} so the order returns to the
     * honest rollup of its brand rows (PARTIALLY_SHIPPED, or SHIPPED if every brand had shipped),
     * never flatly to PAID — so escalation is a round trip, not a one-way street.
     */
    private boolean isAdminEscalation(OrderStatus to) {
        return to == OrderStatus.SHIPPING_PROBLEM
                || to == OrderStatus.AWAITING_ADMIN
                || to == OrderStatus.MANUAL_REVIEW;
    }

    private void assertOwnership(Order order, User buyer) {
        if (!order.getBuyer().getId().equals(buyer.getId())) {
            throw new SecurityException("You do not own this order");
        }
    }

    private Order findById(Long id) {
        return orderRepository.findById(id)
                .orElseThrow(() -> new OrderNotFoundException("Order not found with id: " + id));
    }

    @Transactional(readOnly = true)
    public OrderResponseDto getOrderById(Long orderId) {
        Order order = findById(orderId);
        return mapper.forAdmin(order, mapper.loadRelations(List.of(order)));
    }
}
