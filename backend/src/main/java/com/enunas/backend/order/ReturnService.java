package com.enunas.backend.order;

import com.enunas.backend.brandpartner.BrandPartner;
import com.enunas.backend.exception.OrderNotFoundException;
import com.enunas.backend.order.dto.OrderResponseDto;
import com.enunas.backend.order.dto.ReturnRequestDto;
import com.enunas.backend.order.dto.SaveReturnShipmentDto;
import com.enunas.backend.order.dto.UploadReturnLabelDto;
import com.enunas.backend.product.productvariant.ProductVariant;
import com.enunas.backend.product.productvariant.ProductVariantRepository;
import com.enunas.backend.user.User;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

import com.enunas.backend.withdrawal.WithdrawalDeclarationRepository;
import java.time.Instant;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.stream.Collectors;

/** Returns: request, approve, receive, and the order status that follows from them. */
@Slf4j
@Service
@RequiredArgsConstructor
public class ReturnService {

    private final OrderRepository orderRepository;
    private final ProductVariantRepository productVariantRepository;
    private final ReturnOrderRepository returnOrderRepository;
    private final ApplicationEventPublisher eventPublisher;
    private final ReturnAddressSnapshotFactory returnAddressSnapshotFactory;
    private final OrderShipmentRepository orderShipmentRepository;
    private final OrderLock orderLock;
    private final WithdrawalDeclarationRepository withdrawalRepository;
    private final OrderDtoMapper mapper;

    @PreAuthorize("hasRole('CUSTOMER')")
    @Transactional
    public OrderResponseDto requestReturn(Long orderId, ReturnRequestDto dto, User buyer) {
        // Locked: the remaining-units check + merge below is read-then-write.
        Order order = orderLock.lockFresh(orderId);
        assertOwnership(order, buyer);
        doRequestReturn(order, dto, true);
        return mapper.forCustomer(mapper.toDto(order));
    }

    /** 404 (not 403) for someone else's order or a return that is not on this order. */
    @PreAuthorize("hasRole('CUSTOMER')")
    @Transactional
    public OrderResponseDto saveReturnShipment(Long orderId, String returnNumber, SaveReturnShipmentDto dto, User buyer) {
        Order order = orderLock.lockFresh(orderId);
        if (!order.getBuyer().getId().equals(buyer.getId())) {
            throw new OrderNotFoundException("Order not found with id: " + orderId);
        }
        ReturnOrder ret = returnOrderRepository.findByReturnNumber(returnNumber)
                .filter(r -> r.getOrder().getId().equals(orderId))
                .orElseThrow(() -> new OrderNotFoundException("Return not found: " + returnNumber));
        ret.recordCustomerShipment(dto.carrier(), dto.trackingNumber(), dto.postageCost());
        return mapper.forCustomer(mapper.toDto(order));
    }

    /**
     * Admin-initiated goodwill return: same split/merge logic as the customer path, but bypasses
     * the 14-day Widerruf window. There is no ownership check — an admin can act on any order — and
     * the {@link ReturnOrder#getUser()} on whatever is created is still the order's buyer, since the
     * return is on their behalf, not the admin's.
     */
    @PreAuthorize("hasRole('ADMIN')")
    @Transactional
    public OrderResponseDto adminRequestReturn(Long orderId, ReturnRequestDto dto, User admin) {
        Order order = orderLock.lockFresh(orderId);
        log.info("Admin {} initiating a goodwill return (bypassing the 14-day window) for order {}",
                admin.getEmail(), order.getOrderNumber());
        doRequestReturn(order, dto, false);
        return mapper.toDto(order);
    }

    /**
     * Withdrawal (Widerruf) returns: same-brand items merge into one REQUESTED return. The caller
     * checks the window itself. Items of a brand whose return is already past REQUESTED are skipped:
     * they wait until that one is refunded. Returns the distinct return numbers touched.
     */
    @Transactional(propagation = Propagation.MANDATORY)
    public List<String> requestWithdrawalReturns(Order order, List<Long> orderItemIds) {
        Set<Long> waiting = order.getItems().stream()
                .filter(i -> orderItemIds.contains(i.getId()) && hasReturnPastRequested(order.getId(), i.getBrandId()))
                .map(OrderItem::getId).collect(Collectors.toSet());
        if (!waiting.isEmpty()) {
            log.info("Order {}: withdrawn items {} wait, their brand already has a return in progress",
                    order.getOrderNumber(), waiting);
        }
        return orderItemIds.stream().filter(id -> !waiting.contains(id))
                .flatMap(id -> doRequestReturn(
                        order, new ReturnRequestDto(id, null, ReturnReason.WITHDRAWAL, null), false).stream())
                .map(ReturnOrder::getReturnNumber).distinct().toList();
    }

    private boolean hasReturnPastRequested(Long orderId, Long brandId) {
        return returnOrderRepository
                .findFirstByOrder_IdAndBrand_IdAndStatusNot(orderId, brandId, ReturnStatus.REFUNDED)
                .filter(r -> r.getStatus() != ReturnStatus.REQUESTED).isPresent();
    }

    /** Opens the return for every withdrawn item that was shipped and is not fully on a return yet. */
    void openWithdrawalReturns(Order order) {
        // The unit check matters: doRequestReturn throws on a fully returned item, and after a refund
        // that would roll back money the provider has already paid.
        List<Long> open = OrderFulfilment.of(order, withdrawalRepository.findWithdrawnItemIds(order.getId()),
                        orderShipmentRepository.findByOrder_IdOrderByIdAsc(order.getId()))
                .withdrawnNotReturned(returnOrderRepository.returnedUnits(order.getId())).stream().map(OrderItem::getId).toList();
        if (!open.isEmpty()) requestWithdrawalReturns(order, open);
    }

    /** Creates or merges the brand returns for the request; returns exactly the ones it touched. */
    private List<ReturnOrder> doRequestReturn(Order order, ReturnRequestDto dto, boolean enforceReturnWindow) {
        User buyer = order.getBuyer();
        Long orderId = order.getId();

        // DELIVERED is the entry point, but an order already carrying a return must stay open to
        // further ones: returning brand A's item flips the order to RETURN_REQUESTED, and a
        // DELIVERED-only guard would then make brand B's item unreturnable forever. Which items
        // may still go back is decided per item below, not by the order-level status.
        if (order.getStatus() != OrderStatus.DELIVERED
                && order.getStatus() != OrderStatus.RETURN_REQUESTED
                && order.getStatus() != OrderStatus.RETURN_APPROVED
                && order.getStatus() != OrderStatus.RETURN_RECEIVED) {
            throw new IllegalStateException(
                    "Return can only be requested for DELIVERED orders. Current status: " + order.getStatus());
        }

        // Withdrawal period (§ 355 BGB), see WithdrawalPeriod. A null deliveredAt (should not happen
        // going forward; defensive only) means no time limit rather than blocking everyone.
        if (enforceReturnWindow && order.isWithdrawalPeriodOver(Instant.now())) {
            throw new IllegalStateException(
                    "The 14-day Widerruf window for this order expired on " + order.withdrawalDeadline()
                            + ". Contact support about a goodwill return.");
        }

        // Which items, and how many units of each? (null orderItemId = the whole order's remaining
        // units.) Cancelled items never shipped and were refunded already — never returnable (spec D19).
        // Guard per UNIT: lines may be returned in parts, over several requests.
        Map<Long, Integer> returned = returnOrderRepository.returnedUnits(orderId);
        Map<OrderItem, Integer> unitsToReturn = new LinkedHashMap<>();
        if (dto.orderItemId() == null) {
            for (OrderItem i : order.getItems()) {
                int remaining = !i.isShippable() ? 0 : i.getQuantity() - returned.getOrDefault(i.getId(), 0);
                if (remaining > 0) unitsToReturn.put(i, remaining);
            }
        } else {
            OrderItem item = order.getItems().stream()
                    .filter(i -> i.getId().equals(dto.orderItemId()))
                    .findFirst()
                    .orElseThrow(() -> new IllegalArgumentException(
                            "OrderItem " + dto.orderItemId() + " does not belong to this order"));
            if (!item.isShippable()) {
                throw new IllegalStateException("OrderItem " + item.getId()
                        + " was cancelled or withdrawn before shipment and cannot be returned.");
            }
            int remaining = item.getQuantity() - returned.getOrDefault(item.getId(), 0);
            if (remaining <= 0) {
                throw new IllegalStateException("All units of item " + item.getId() + " are already on a return.");
            }
            int units = dto.quantity() != null ? dto.quantity() : remaining;
            if (units > remaining) {
                throw new IllegalArgumentException(
                        "Only " + remaining + " unit(s) of item " + item.getId() + " can still be returned.");
            }
            unitsToReturn.put(item, units);
        }
        if (unitsToReturn.isEmpty()) {
            throw new IllegalStateException(
                    "All requested items on order " + order.getOrderNumber() + " have already been returned");
        }

        // Split by brand: goods physically travel to different places, so each brand gets its own
        // return with its own number, address snapshot, approval and refund.
        Map<Long, Map<OrderItem, Integer>> itemsByBrand = new LinkedHashMap<>();
        for (Map.Entry<OrderItem, Integer> e : unitsToReturn.entrySet()) {
            Long brandId = e.getKey().getBrandId();
            if (brandId == null) {
                throw new IllegalStateException(
                        "OrderItem " + e.getKey().getId() + " has no brand — cannot route a return for it");
            }
            itemsByBrand.computeIfAbsent(brandId, k -> new LinkedHashMap<>()).put(e.getKey(), e.getValue());
        }

        // At most one ACTIVE (non-REFUNDED) return may exist per (order, brand) — enforced here and
        // backed by the partial unique index in V15. A brand's items join its existing open return
        // while that return is still REQUESTED (the customer is still assembling what they're
        // sending back); once it has moved past REQUESTED, the physical/refund lifecycle for what
        // was already requested has started, so a new item for that brand must wait.
        List<ReturnOrder> touched = new ArrayList<>();
        List<String> blockedBrandNames = new ArrayList<>();

        for (Map.Entry<Long, Map<OrderItem, Integer>> entry : itemsByBrand.entrySet()) {
            Long brandId = entry.getKey();
            Map<OrderItem, Integer> brandUnits = entry.getValue();
            BrandPartner brand = brandUnits.keySet().iterator().next().getVariant().getProduct().getBrand();

            Optional<ReturnOrder> active = returnOrderRepository
                    .findFirstByOrder_IdAndBrand_IdAndStatusNot(orderId, brandId, ReturnStatus.REFUNDED);

            if (active.isPresent() && active.get().getStatus() != ReturnStatus.REQUESTED) {
                blockedBrandNames.add(brand != null ? brand.getBrandName() : ("brand " + brandId));
                log.warn("Return request for order {} skips brand {} — its existing return {} is already {}",
                        order.getOrderNumber(), brandId, active.get().getReturnNumber(), active.get().getStatus());
                continue;
            }

            ReturnOrder returnOrder;
            if (active.isPresent()) {
                // Merge into the existing REQUESTED return — same brand, same destination, one
                // return number. Snapshot/status/timestamps are untouched; only items are added.
                returnOrder = active.get();
            } else {
                returnOrder = returnOrderRepository.save(ReturnOrder.create(
                        generateReturnNumber(), order, buyer, brand, dto.reason(), dto.description()));
                // Snapshot the address NOW, so the customer sees it immediately (rather than only
                // after admin approval) and it stays fixed if the brand later moves warehouses.
                returnOrder.applyShipToSnapshot(
                        returnAddressSnapshotFactory.create(brand, returnOrder.getReturnNumber()));
            }

            for (Map.Entry<OrderItem, Integer> e : brandUnits.entrySet()) {
                returnOrder.getItems().stream()
                        .filter(ri -> ri.getOrderItem().getId().equals(e.getKey().getId()))
                        .findFirst()
                        .ifPresentOrElse(
                                ri -> ri.setQuantityReturned(ri.getQuantityReturned() + e.getValue()),
                                () -> returnOrder.addItem(ReturnItem.builder()
                                        .orderItem(e.getKey()).quantityReturned(e.getValue()).build()));
            }
            touched.add(returnOrderRepository.save(returnOrder));
        }

        if (touched.isEmpty()) {
            throw new IllegalStateException(
                    "Cannot request this return: " + String.join(", ", blockedBrandNames)
                            + " already have a return in progress for this order. Wait until it completes.");
        }

        // Same rule as every other transition: the order tracks its least-advanced return, which a
        // brand-new REQUESTED one now is.
        orderRepository.save(syncOrderStatus(order));
        log.info("Return requested for order {} by {} — {} brand return(s) touched: {}{}",
                order.getOrderNumber(), buyer.getEmail(), touched.size(),
                touched.stream().map(ReturnOrder::getReturnNumber).toList(),
                blockedBrandNames.isEmpty() ? "" : " (blocked: " + blockedBrandNames + ")");
        return touched;
    }

    @PreAuthorize("hasRole('ADMIN')")
    @Transactional
    public OrderResponseDto approveReturn(String returnNumber) {
        ReturnOrder returnOrder = findReturnByNumber(returnNumber);
        Order order = returnOrder.getOrder();

        if (returnOrder.getStatus() != ReturnStatus.REQUESTED) {
            throw new IllegalStateException("Can only approve a return in REQUESTED status. Current: "
                    + returnOrder.getStatus());
        }

        returnOrder.setStatus(ReturnStatus.APPROVED);
        returnOrder.setApprovedAt(LocalDateTime.now());
        // labelStatus is already PENDING from creation — approval just makes uploading one valid
        // (see ReturnOrder.applyBrandUploadedLabel's state guard).
        returnOrderRepository.save(returnOrder);

        Order saved = orderRepository.save(syncOrderStatus(order));

        // Publish AFTER_COMMIT so a mail failure can never roll back this approval. The address is
        // read from the return's own snapshot, so the listener needs no DB access — and each brand
        // return produces its own email naming that brand and its own destination.
        eventPublisher.publishEvent(new ReturnApprovedEvent(
                order.getBuyer().getEmail(),
                order.getOrderNumber(),
                returnOrder.getReturnNumber(),
                returnOrder.getBrand() != null ? returnOrder.getBrand().getBrandName() : null,
                returnOrder.getShipToFormatted()));

        log.info("Return {} approved for order {} (brand {})", returnNumber, order.getOrderNumber(),
                returnOrder.getBrand() != null ? returnOrder.getBrand().getId() : null);
        return mapper.toDto(saved);
    }

    /**
     * Goods-received confirmation. The brand confirms its own return; admin is the fallback. Also valid
     * as a late arrival after an override refund (REFUNDED, never received): stock is restored and the
     * status stays REFUNDED. Authorization is on the controllers; brand ownership is checked here.
     */
    @Transactional
    public OrderResponseDto receiveReturn(String returnNumber, ReceivedBy by, User actor) {
        ReturnOrder returnOrder = lockedReturn(returnNumber);
        Order order = returnOrder.getOrder();

        if (by == ReceivedBy.BRAND) requireOwnReturn(returnOrder, actor);
        boolean lateAfterRefund = returnOrder.getStatus() == ReturnStatus.REFUNDED
                && returnOrder.getReceivedAt() == null;
        if (returnOrder.getStatus() != ReturnStatus.APPROVED && !lateAfterRefund) {
            throw new IllegalStateException("Can only receive a return in APPROVED status. Current: "
                    + returnOrder.getStatus());
        }

        for (ReturnItem item : returnOrder.getItems()) {
            ProductVariant variant = item.getOrderItem().getVariant();
            productVariantRepository.restoreStock(variant.getId(), item.getQuantityReturned());
        }

        if (!lateAfterRefund) returnOrder.setStatus(ReturnStatus.RECEIVED);
        returnOrder.setReceivedAt(LocalDateTime.now());
        returnOrder.setReceivedBy(by);
        returnOrderRepository.save(returnOrder);

        log.info("Return {} received ({}) for order {} — variant stock restored", returnNumber, by,
                order.getOrderNumber());
        Order saved = orderRepository.save(syncOrderStatus(order));
        return by == ReceivedBy.BRAND ? mapper.toBrandScopedDto(saved, actor, mapper.loadRelations(List.of(saved))) : mapper.toDto(saved);
    }

    /**
     * Brand uploads a label it obtained itself for its own return. Ownership is checked against
     * the return's brand — not against order-item creators — since a return already carries the
     * specific brand it belongs to.
     */
    @PreAuthorize("hasRole('BRAND_PARTNER')")
    @Transactional
    public OrderResponseDto uploadReturnLabel(String returnNumber, UploadReturnLabelDto dto, User brandPartner) {
        ReturnOrder returnOrder = findReturnByNumber(returnNumber);
        requireOwnReturn(returnOrder, brandPartner);

        returnOrder.applyBrandUploadedLabel(dto.getCarrier(), dto.getTrackingNumber(), dto.getLabelUrl());
        returnOrderRepository.save(returnOrder);

        log.info("BrandPartner {} uploaded return label for {} (carrier={}, tracking={})",
                brandPartner.getEmail(), returnNumber, dto.getCarrier(), dto.getTrackingNumber());
        Order order = returnOrder.getOrder();
        return mapper.toBrandScopedDto(order, brandPartner, mapper.loadRelations(List.of(order)));
    }

    /** A foreign return answers like an unknown number, so a brand cannot learn which numbers exist. */
    private static void requireOwnReturn(ReturnOrder returnOrder, User actor) {
        BrandPartner brand = returnOrder.getBrand();
        if (brand == null || brand.getUser() == null || !brand.getUser().getId().equals(actor.getId())) {
            throw returnNotFound(returnOrder.getReturnNumber());
        }
    }

    private static IllegalArgumentException returnNotFound(String returnNumber) {
        return new IllegalArgumentException("Return not found: " + returnNumber);
    }

    /** The return, read after taking its order's lock so nothing stale survives from an earlier phase. */
    ReturnOrder lockedReturn(String returnNumber) {
        orderLock.lockFresh(findReturnByNumber(returnNumber).getOrder().getId());
        return findReturnByNumber(returnNumber);
    }

    private ReturnOrder findReturnByNumber(String returnNumber) {
        return returnOrderRepository.findByReturnNumber(returnNumber)
                .orElseThrow(() -> returnNotFound(returnNumber));
    }

    /**
     * Resolves the single return on an order, for the deprecated order-scoped admin endpoints.
     * Rejects multi-brand orders rather than guessing — silently acting on the first brand is the
     * class of bug this whole change exists to remove.
     */
    // ===== Deprecated order-scoped entry points, for callers still addressing returns by order.
    // They resolve the order's single return and delegate; a multi-brand order raises 409. =====

    // approveReturnByOrder/receiveReturnByOrder call approveReturn/receiveReturn as a plain
    // in-class method call (this.foo(...)) — Spring's @Transactional is proxy-based and never
    // intercepts that kind of self-invocation, so the callee's own @Transactional is silently
    // inert here and each shim needs its OWN @Transactional to actually get one. Without it,
    // receiveReturnByOrder 500s (InvalidDataAccessApiUsageException: "No active transaction for
    // update or delete query" — ProductVariantRepository.restoreStock is a bare @Modifying query,
    // which requires an active transaction and has none from a proxy-bypassing caller) and
    // approveReturnByOrder silently loses atomicity between its two repository saves.

    @Deprecated
    @PreAuthorize("hasRole('ADMIN')")
    @Transactional
    public OrderResponseDto approveReturnByOrder(Long orderId) {
        return approveReturn(resolveSoleReturn(orderId).getReturnNumber());
    }

    @Deprecated
    @PreAuthorize("hasRole('ADMIN')")
    @Transactional
    public OrderResponseDto receiveReturnByOrder(Long orderId) {
        return receiveReturn(resolveSoleReturn(orderId).getReturnNumber(), ReceivedBy.ADMIN, null);
    }

    private ReturnOrder resolveSoleReturn(Long orderId) {
        List<ReturnOrder> returns = returnOrderRepository.findByOrder_IdOrderByIdAsc(orderId);
        if (returns.isEmpty()) {
            throw new IllegalStateException("No return found for order id: " + orderId);
        }
        if (returns.size() > 1) {
            throw new MultipleReturnsException(orderId,
                    returns.stream().map(ReturnOrder::getReturnNumber).toList());
        }
        return returns.get(0);
    }

    /**
     * Recomputes the order-level status from its returns. {@link #} is a single field
     * and cannot express "brand A received, brand B still requested", so it tracks the LEAST
     * advanced open return — the order is only as far along as its slowest brand. REFUNDED requires
     * every return to be refunded AND every item to be covered, so a partial return never makes a
     * whole order look refunded.
     */
    Order syncOrderStatus(Order order) {
        List<ReturnOrder> returns = returnOrderRepository.findByOrder_IdOrderByIdAsc(order.getId());
        if (returns.isEmpty()) return order;

        boolean allRefunded = returns.stream().allMatch(r -> r.getStatus() == ReturnStatus.REFUNDED);
        if (allRefunded && ReturnCoverage.allItemsCovered(order, returns)) {
            order.setStatus(OrderStatus.REFUNDED);
            return order;
        }

        ReturnStatus least = returns.stream()
                .map(ReturnOrder::getStatus)
                .min(Comparator.comparingInt(ReturnStatus::ordinal))
                .orElse(ReturnStatus.REQUESTED);
        order.setStatus(switch (least) {
            case REQUESTED -> OrderStatus.RETURN_REQUESTED;
            case APPROVED  -> OrderStatus.RETURN_APPROVED;
            case RECEIVED  -> OrderStatus.RETURN_RECEIVED;
            case REFUNDED  -> OrderStatus.RETURN_RECEIVED; // refunded but not all items covered
        });
        return order;
    }

    private String generateReturnNumber() {
        return OrderNumbers.generate("RET", c -> returnOrderRepository.findByReturnNumber(c).isPresent());
    }

    private void assertOwnership(Order order, User buyer) {
        if (!order.getBuyer().getId().equals(buyer.getId())) {
            throw new SecurityException("You do not own this order");
        }
    }
}
