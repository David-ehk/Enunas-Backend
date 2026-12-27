package com.enunas.backend.order;

import com.enunas.backend.order.dto.OrderItemResponseDto;
import com.enunas.backend.order.dto.OrderResponseDto;
import com.enunas.backend.order.dto.OrderShipmentDto;
import com.enunas.backend.order.dto.ReturnSummaryDto;
import com.enunas.backend.order.dto.ShippingSnapshotDto;
import com.enunas.backend.order.dto.UpsellMargin;
import com.enunas.backend.media.storage.MediaUrlResolver;
import com.enunas.backend.payment.Payment;
import com.enunas.backend.payment.PaymentRepository;
import com.enunas.backend.discount.DiscountType;
import com.enunas.backend.user.User;
import lombok.RequiredArgsConstructor;

import com.enunas.backend.withdrawal.WithdrawalDeclarationRepository;
import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;

import org.springframework.stereotype.Component;

/** Builds the order answers: the full one for the admin, the customer's and the one a brand may see. */
@Component
@RequiredArgsConstructor
class OrderDtoMapper {

    private final PaymentRepository paymentRepository;
    private final ReturnOrderRepository returnOrderRepository;
    private final OrderShippingSnapshotRepository orderShippingSnapshotRepository;
    private final OrderShipmentRepository orderShipmentRepository;
    private final MediaUrlResolver mediaUrlResolver;
    private final WithdrawalDeclarationRepository withdrawalRepository;

    /** The customer view of an order: everything except the admin-only parts and the brands' problem reports. */
    OrderResponseDto forCustomer(OrderResponseDto dto) {
        var builder = dto.toBuilder().cancelClaimedAt(null)
                .shipments(dto.getShipments().stream().map(OrderShipmentDto::withoutProblem).toList());
        if (dto.getReturns() != null) {
            builder.returns(dto.getReturns().stream().map(ReturnSummaryDto::withoutOverrideReason).toList());
        }
        return builder.build();
    }

    /**
     * The three side tables every order DTO needs — shipping snapshots, per-brand shipments and
     * per-brand returns — pre-grouped by order id. Both mappers read only from here, so a page of
     * N orders costs a fixed 2-3 queries instead of 2-3 per order (a 20-order list page was 40-60
     * round trips). Single-order callers pass {@code loadRelations(List.of(order))}, which issues
     * exactly the same queries the mappers used to issue inline.
     */
    record OrderRelations(
            Map<Long, List<OrderShippingSnapshot>> snapshots,
            Map<Long, List<OrderShipment>> shipments,
            Map<Long, List<ReturnOrder>> returns,
            Map<Long, Payment> payments,
            Set<Long> withdrawnItemIds) {

        List<OrderShippingSnapshot> snapshotsOf(Long orderId) {
            return snapshots.getOrDefault(orderId, List.of());
        }

        List<OrderShipment> shipmentsOf(Long orderId) {
            return shipments.getOrDefault(orderId, List.of());
        }

        List<ReturnOrder> returnsOf(Long orderId) {
            return returns.getOrDefault(orderId, List.of());
        }

        /** Null when the order has no payment row yet, or the provider has not issued an id. */
        String paymentIdOf(Long orderId) {
            Payment payment = payments.get(orderId);
            return payment == null ? null : payment.getTransactionId();
        }

        /** Null when the order has no payment row, or its payment was never captured. */
        LocalDateTime paidAtOf(Long orderId) {
            Payment payment = payments.get(orderId);
            return payment == null ? null : payment.getPaidAt();
        }

        Payment paymentOf(Long orderId) {
            return payments.get(orderId);
        }
    }

    /**
     * One batched load of everything {@link #toDto} / {@link #toBrandScopedDto} need for a whole
     * page of orders. Returns are only fetched when at least one order on the page is actually in
     * a return-like status — same condition the mappers apply per order, so a page of ordinary
     * orders never pays for the returns query.
     *
     * <p>Every {@code getOrder().getId()} below reads an already-managed Order (the page query
     * loaded them in this same persistence context), so grouping never triggers a proxy load.
     */
    OrderRelations loadRelations(List<Order> orders) {
        List<Long> orderIds = orders.stream().map(Order::getId).toList();
        if (orderIds.isEmpty()) {
            return new OrderRelations(Map.of(), Map.of(), Map.of(), Map.of(), Set.of());
        }

        Map<Long, List<OrderShippingSnapshot>> snapshots = orderShippingSnapshotRepository
                .findByOrderIdInOrderByIdAsc(orderIds).stream()
                .collect(Collectors.groupingBy(OrderShippingSnapshot::getOrderId));
        Map<Long, List<OrderShipment>> shipments = orderShipmentRepository
                .findByOrder_IdInOrderByIdAsc(orderIds).stream()
                .collect(Collectors.groupingBy(s -> s.getOrder().getId()));

        boolean anyReturnLike = orders.stream().anyMatch(o -> isReturnLikeStatus(o.getStatus()));
        Map<Long, List<ReturnOrder>> returns = anyReturnLike
                ? returnOrderRepository.findByOrder_IdInOrderByIdAsc(orderIds).stream()
                        .collect(Collectors.groupingBy(r -> r.getOrder().getId()))
                : Map.of();

        // payments.order_id is unique, so this is at most one row per order and never overwrites a
        // sibling.
        Map<Long, Payment> payments = paymentRepository.findByOrderIdIn(orderIds).stream()
                .collect(Collectors.toMap(p -> p.getOrder().getId(), p -> p));

        return new OrderRelations(snapshots, shipments, returns, payments,
                withdrawalRepository.findWithdrawnItemIdsByOrders(orderIds));
    }

    OrderResponseDto toDto(Order order) {
        return toDto(order, loadRelations(List.of(order)));
    }

    /** The admin's view: {@link #toDto} plus what an upsell offer cost Enunas. */
    OrderResponseDto forAdmin(Order order, OrderRelations relations) {
        OrderResponseDto dto = toDto(order, relations);
        return order.getUpsellOfferId() == null ? dto
                : dto.toBuilder().upsellMargin(UpsellMargin.of(order.getItems())).build();
    }

    /**
     * Attaches the provider payment id to a DTO built by the plain {@code OrderResponseDto.from}
     * mappers, which know nothing about payments. One extra lookup, and only on the single-order
     * admin paths — page responses go through {@link #loadRelations}, which batches it.
     */
    OrderResponseDto withPaymentId(OrderResponseDto dto, Long orderId) {
        Payment payment = paymentRepository.findByOrderId(orderId).orElse(null);
        markWithdrawn(dto, withdrawalRepository.findWithdrawnItemIds(orderId));
        return dto.toBuilder()
                .molliePaymentId(payment == null ? null : payment.getTransactionId())
                .paidAt(payment == null ? null : payment.getPaidAt())
                .awaitingBankTransfer(awaitingBankTransfer(dto.getStatus(), payment))
                .build();
    }

    /**
     * Maps an Order to its DTO, attaching every return on the order — one per brand — so the
     * customer sees which items go where. Each return carries its own snapshotted ship-to address;
     * nothing is re-derived from the order's items here.
     */
    OrderResponseDto toDto(Order order, OrderRelations relations) {
        OrderResponseDto base;
        if (isReturnLikeStatus(order.getStatus())) {
            List<ReturnOrder> returns = relations.returnsOf(order.getId());
            base = !returns.isEmpty()
                    ? OrderResponseDto.withReturns(order, returns, mediaUrlResolver)
                    : OrderResponseDto.from(order, mediaUrlResolver);
        } else {
            base = OrderResponseDto.from(order, mediaUrlResolver);
        }

        markWithdrawn(base, relations.withdrawnItemIds());
        return base.toBuilder()
                .shippingSnapshots(ShippingSnapshotDto.listFrom(order, relations.snapshotsOf(order.getId())))
                .shipments(relations.shipmentsOf(order.getId()).stream().map(OrderShipmentDto::from).toList())
                .molliePaymentId(relations.paymentIdOf(order.getId()))
                .paidAt(relations.paidAtOf(order.getId()))
                .awaitingBankTransfer(awaitingBankTransfer(order.getStatus(), relations.paymentOf(order.getId())))
                .build();
    }

    /** The payment row keeps its last answer after the order moved on, so the order status decides too. */
    private static boolean awaitingBankTransfer(OrderStatus status, Payment payment) {
        return status == OrderStatus.PENDING && payment != null && payment.isAwaitingBankTransfer();
    }

    private static void markWithdrawn(OrderResponseDto dto, Set<Long> withdrawnItemIds) {
        dto.getItems().forEach(item -> item.setWithdrawn(withdrawnItemIds.contains(item.getId())));
    }

    private boolean isReturnLikeStatus(OrderStatus status) {
        return status == OrderStatus.RETURN_REQUESTED
                || status == OrderStatus.RETURN_APPROVED
                || status == OrderStatus.RETURN_RECEIVED
                || status == OrderStatus.REFUNDED;
    }

    /**
     * Scopes an order to exactly what one brand partner may see on a (possibly multi-brand) order:
     * their own line items, their own shipping snapshot, their own return (if any), and an order
     * total recomputed from just those — never another brand's items, shipping revenue, return
     * details, or unit prices. Every /brand/orders/** endpoint must use this, never {@link #toDto}
     * (which is the full, unfiltered view — correct for the customer's own GET /orders and for
     * admin oversight, both of which are allowed to see the whole order).
     *
     * total = subtotal − discountAmount + shippingTotal, same formula as {@link Order#computeTotal()},
     * just re-derived from this brand's own items/snapshot instead of the whole order's.
     */
    OrderResponseDto toBrandScopedDto(Order order, User brandPartner, OrderRelations relations) {
        List<OrderItem> ownItems = order.getItems().stream()
                .filter(item -> item.getVariant().getProduct().getCreator().getId().equals(brandPartner.getId()))
                .toList();
        if (ownItems.isEmpty()) {
            throw new SecurityException("This order does not contain any of your products");
        }
        Long brandId = ownItems.get(0).getBrandId();

        List<OrderShippingSnapshot> ownSnapshots = relations.snapshotsOf(order.getId()).stream()
                .filter(s -> brandId.equals(s.getBrandPartnerId()))
                .toList();

        BigDecimal subtotal = ownItems.stream()
                .map(OrderItem::getLineTotal).reduce(BigDecimal.ZERO, BigDecimal::add);
        // customerGrossAfterDiscount is null on pre-V5 legacy rows (see OrderItem) — falls back to
        // the pre-discount lineTotal, same as those rows always did for the whole-order total.
        BigDecimal customerGrossAfterDiscount = ownItems.stream()
                .map(i -> i.getCustomerGrossAfterDiscount() != null ? i.getCustomerGrossAfterDiscount() : i.getLineTotal())
                .reduce(BigDecimal.ZERO, BigDecimal::add);
        BigDecimal discountAmount = subtotal.subtract(customerGrossAfterDiscount);
        BigDecimal shippingTotal = ownSnapshots.stream()
                .map(OrderShippingSnapshot::getAmount).reduce(BigDecimal.ZERO, BigDecimal::add);
        // Same result as Order.computeTotal()'s subtotal − discount + shipping, stated directly:
        // customerGrossAfterDiscount IS subtotal minus this brand's discount share.
        BigDecimal total = customerGrossAfterDiscount.add(shippingTotal);

        // Always exactly one entry: this brand's own shipment row if it exists, or a synthesized
        // AWAITING_SHIPMENT placeholder if it doesn't — a row only gets created the moment this
        // brand first ships or reports a problem (same convention as ReturnOrder: no row = nothing
        // has happened yet), but the caller shouldn't have to distinguish "no row" from "confirmed
        // not shipped" themselves.
        OrderShipmentDto ownShipment = relations.shipmentsOf(order.getId()).stream()
                .filter(s -> brandId.equals(s.getBrand().getId()))
                .findFirst()
                .map(OrderShipmentDto::from)
                .orElseGet(() -> OrderShipmentDto.awaiting(brandId, ownItems.get(0).getBrandSnapshotName()));
        List<OrderShipmentDto> ownShipments = List.of(ownShipment);

        var builder = OrderResponseDto.builder()
                .id(order.getId())
                .orderNumber(order.getOrderNumber())
                .buyerId(order.getBuyer().getId())
                // No buyerEmail: with the order number it is enough to submit the public withdrawal form.
                .status(brandScopedStatus(order.getStatus(), ownShipment.getStatus()))
                .shippingAddress(order.getShippingAddress())
                .items(ownItems.stream().map(item -> OrderItemResponseDto.from(item, mediaUrlResolver)).toList())
                .subtotal(subtotal)
                .discountAmount(discountAmount)
                .shippingTotal(shippingTotal)
                .shippingSnapshots(ShippingSnapshotDto.listFrom(order, ownSnapshots))
                .shipments(ownShipments)
                // Scoped to THIS brand's own shipment row, not Order.isShippingProblem() — that
                // order-wide flag is true if ANY brand had a problem, and exposing it raw here
                // would leak "some other brand on this order has an issue" to a brand that has no
                // business knowing that.
                .hasShippingProblem(ownShipments.stream().anyMatch(s -> s.getStatus() == ShipmentStatus.PROBLEM))
                .total(total)
                .currency(order.getCurrency())
                .notes(order.getNotes())
                .cancellationReason(order.getCancelClaimedAt() == null ? order.getCancellationReason() : null)
                .createdAt(order.getCreatedAt())
                .updatedAt(order.getUpdatedAt());

        // A BRAND code belongs to one brand and only lowers its own items; the others must not see it.
        boolean foreignCode = order.getDiscountType() == DiscountType.BRAND && discountAmount.signum() == 0;
        if (!foreignCode) {
            builder.discountCode(order.getDiscountCode())
                    .discountType(order.getDiscountType())
                    .discountPercent(order.getDiscountPercent());
        }

        if (isReturnLikeStatus(order.getStatus())) {
            List<ReturnOrder> ownReturns = relations.returnsOf(order.getId()).stream()
                    .filter(r -> r.getBrand() != null && brandId.equals(r.getBrand().getId()))
                    .toList();
            if (!ownReturns.isEmpty()) {
                builder.returns(ownReturns.stream()
                        .map(r -> ReturnSummaryDto.from(r).withoutOverrideReason()).toList());
                if (ownReturns.size() == 1) {
                    ReturnOrder ret = ownReturns.get(0);
                    builder.returnNumber(ret.getReturnNumber())
                            .returnReason(ret.getReason() != null ? ret.getReason().name() : null)
                            .returnDescription(ret.getDescription())
                            .returnRequestedAt(ret.getRequestedAt())
                            .returnShipToAddress(ret.getShipToFormatted());
                }
            }
        }
        OrderResponseDto dto = builder.build();
        markWithdrawn(dto, relations.withdrawnItemIds());
        return dto;
    }

    /**
     * The order-lifecycle status as it applies to ONE brand on a (possibly multi-brand) order.
     *
     * <p>While the order is in the shipping phase, {@link Order#getStatus()} is an order-wide
     * rollup ({@link OrderShipmentRollup#syncShipmentStatus}): PARTIALLY_SHIPPED / SHIPPED reflect how far the OTHER
     * brands on the order have got, and handing that to a brand that hasn't shipped yet leaks their
     * progress. Re-derive it from this brand's own {@link OrderShipment} instead — the same record
     * that already scopes {@code shipments[]} and {@code hasShippingProblem} in this DTO:
     * AWAITING_SHIPMENT (or no row) &rarr; PAID, SHIPPED &rarr; SHIPPED, PROBLEM &rarr;
     * SHIPPING_PROBLEM.
     *
     * <p>Outside the shipping phase (PENDING, DELIVERED, the return-like statuses, CANCELLED, and
     * the admin escalation statuses) the order-wide status is passed through unchanged — identical
     * to the behaviour before this scoping was added, and the branch {@code syncShipmentStatus}
     * never touches. A single-brand order is unaffected in every phase: its rollup already equals
     * its one brand's shipment state.
     */
    private OrderStatus brandScopedStatus(OrderStatus orderStatus, ShipmentStatus ownShipment) {
        return switch (orderStatus) {
            case PAID, PARTIALLY_SHIPPED, SHIPPED -> switch (ownShipment) {
                case AWAITING_SHIPMENT -> OrderStatus.PAID;
                case SHIPPED -> OrderStatus.SHIPPED;
                case PROBLEM -> OrderStatus.SHIPPING_PROBLEM;
            };
            default -> orderStatus;
        };
    }
}
