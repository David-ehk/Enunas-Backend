package com.enunas.backend.order;

import com.enunas.backend.brandpartner.BrandPartner;
import com.enunas.backend.brandpartner.BrandReturnAddress;
import com.enunas.backend.brandpartner.BrandPartnerRepository;
import com.enunas.backend.exception.OrderNotFoundException;
import com.enunas.backend.order.dto.CancelOrderDto;
import com.enunas.backend.order.dto.OrderItemResponseDto;
import com.enunas.backend.order.dto.OrderResponseDto;
import com.enunas.backend.order.dto.OrderShipmentDto;
import com.enunas.backend.order.dto.ReconcileOrderCancelDto;
import com.enunas.backend.order.dto.ReturnRequestDto;
import com.enunas.backend.order.dto.SaveReturnShipmentDto;
import com.enunas.backend.order.dto.ReturnSummaryDto;
import com.enunas.backend.order.dto.ShipmentConfirmationDto;
import com.enunas.backend.order.dto.ShippingProblemDto;
import com.enunas.backend.order.dto.ShippingSnapshotDto;
import com.enunas.backend.order.dto.UploadReturnLabelDto;
import com.enunas.backend.exception.PaymentException;
import com.enunas.backend.exception.PaymentRejectedException;
import com.enunas.backend.media.storage.MediaUrlResolver;
import com.enunas.backend.payment.Payment;
import com.enunas.backend.payment.PaymentProvider;
import com.enunas.backend.payment.PaymentRepository;
import com.enunas.backend.payment.PaymentStatus;
import com.enunas.backend.payment.RefundCommand;
import com.enunas.backend.payment.RefundVerifier;
import com.enunas.backend.payment.alert.PaymentAlertService;
import com.enunas.backend.product.productvariant.ProductVariant;
import com.enunas.backend.product.productvariant.ProductVariantRepository;
import com.enunas.backend.ledger.LedgerService;
import com.enunas.backend.discount.DiscountService;
import com.enunas.backend.discount.DiscountType;
import com.enunas.backend.upsell.UpsellOfferService;
import com.enunas.backend.user.User;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionTemplate;

import com.enunas.backend.withdrawal.WithdrawalDeclarationRepository;
import java.math.BigDecimal;
import java.time.Instant;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.EnumSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.stream.Collectors;

@Slf4j
@Service
@RequiredArgsConstructor
public class OrderService {

    private final OrderRepository orderRepository;
    private final ProductVariantRepository productVariantRepository;
    private final PaymentRepository paymentRepository;
    private final BrandPartnerRepository brandPartnerRepository;
    private final ReturnOrderRepository returnOrderRepository;
    private final PaymentProvider paymentProvider;
    private final PaymentAlertService paymentAlertService;
    private final LedgerService ledgerService;
    private final DiscountService discountService;
    private final ApplicationEventPublisher eventPublisher;
    private final ReturnAddressSnapshotFactory returnAddressSnapshotFactory;
    private final OrderShippingSnapshotRepository orderShippingSnapshotRepository;
    private final OrderShipmentRepository orderShipmentRepository;
    private final TransactionTemplate transactionTemplate;
    private final OrderLock orderLock;
    private final OrderShipmentRollup shipmentRollup;
    private final MediaUrlResolver mediaUrlResolver;
    private final UpsellOfferService upsellOfferService;
    private final FounderNoteService founderNoteService;
    private final WithdrawalDeclarationRepository withdrawalRepository;

    // ===== Customer =====

    @Transactional(readOnly = true)
    @PreAuthorize("hasRole('CUSTOMER')")
    public Page<OrderResponseDto> getMyOrders(User buyer, Pageable pageable) {
        Page<Order> page = orderRepository.findByBuyerOrderByCreatedAtDesc(buyer, pageable);
        OrderRelations relations = loadRelations(page.getContent());
        return page.map(order -> forCustomer(toDto(order, relations)));
    }

    @Transactional(readOnly = true)
    @PreAuthorize("hasRole('CUSTOMER')")
    public OrderResponseDto getMyOrderById(Long orderId, User buyer) {
        Order order = findById(orderId);
        assertOwnership(order, buyer);
        return forCustomer(toDto(order));
    }

    /** The customer view of an order: everything except the admin-only parts and the brands' problem reports. */
    private OrderResponseDto forCustomer(OrderResponseDto dto) {
        var builder = dto.toBuilder().cancelClaimedAt(null)
                .shipments(dto.getShipments().stream().map(OrderShipmentDto::withoutProblem).toList());
        if (dto.getReturns() != null) {
            builder.returns(dto.getReturns().stream().map(ReturnSummaryDto::withoutOverrideReason).toList());
        }
        return builder.build();
    }

    @PreAuthorize("hasRole('CUSTOMER')")
    @Transactional
    public OrderResponseDto requestReturn(Long orderId, ReturnRequestDto dto, User buyer) {
        // Locked: the remaining-units check + merge below is read-then-write.
        Order order = orderLock.lockFresh(orderId);
        assertOwnership(order, buyer);
        doRequestReturn(order, dto, true);
        return forCustomer(toDto(order));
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
        return forCustomer(toDto(order));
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
        return toDto(order);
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
        Set<Long> withdrawn = withdrawalRepository.findWithdrawnItemIds(order.getId());
        Map<Long, Integer> returned = returnOrderRepository.returnedUnits(order.getId());
        // The unit check matters: doRequestReturn throws on a fully returned item, and after a refund
        // that would roll back money the provider has already paid.
        List<Long> open = order.getItems().stream()
                .filter(i -> withdrawn.contains(i.getId()) && i.isShippable()
                        && returned.getOrDefault(i.getId(), 0) < i.getQuantity())
                .map(OrderItem::getId).toList();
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

    // ===== BrandPartner =====

    @Transactional(readOnly = true)
    @PreAuthorize("hasRole('BRAND_PARTNER')")
    public Page<OrderResponseDto> getMyBrandOrders(User brandPartner, Pageable pageable) {
        Page<Order> page = orderRepository.findByBrandPartnerCreatorId(brandPartner.getId(), pageable);
        OrderRelations relations = loadRelations(page.getContent());
        return page.map(order -> toBrandScopedDto(order, brandPartner, relations));
    }

    /**
     * Per-brand shipment confirmation (see {@link OrderShipment}). Used to flip the WHOLE order to
     * SHIPPED — corrupting every other brand's still-pending shipment on the same multi-brand
     * order. Now: finds-or-creates this brand's own {@link OrderShipment} row and recomputes
     * {@link Order#getStatus()} as an honest rollup ({@link OrderShipmentRollup#syncShipmentStatus}) — never touches
     * another brand's data.
     */
    @PreAuthorize("hasRole('BRAND_PARTNER')")
    @Transactional
    public OrderResponseDto confirmShipment(Long orderId, ShipmentConfirmationDto dto, User brandPartner) {
        BrandOrder own = lockForBrand(orderId, brandPartner);
        Order order = own.order();
        BrandPartner brand = own.brand();
        shipmentRollup.assertBrandHasActiveItems(order, brand);

        OrderShipment shipment = resolveOrCreateShipment(order, brand);
        if (shipment.getStatus() == ShipmentStatus.SHIPPED) {
            throw new IllegalStateException(
                    "Your items on order " + order.getOrderNumber() + " were already marked shipped.");
        }
        assertInShippingWindow(order, "Shipment can only be confirmed");
        assertCancelNotStuck(order);
        // Read before the shipment changes: once it is SHIPPED nothing counts as open any more.
        List<OrderItem> withdrawn = openWithdrawnItems(order, brand.getId());
        if (!withdrawn.isEmpty() && !dto.isWithdrawnItemsShipped()) {
            throw new IllegalStateException("Zu Bestellung " + order.getOrderNumber()
                    + " liegt ein Widerruf vor. Bitte beantworte zuerst den Widerruf: "
                    + "\"Nicht versendet\" oder \"Schon versendet\".");
        }
        if (withdrawn.isEmpty() && dto.isWithdrawnItemsShipped()) {
            throw new IllegalStateException("Zu Bestellung " + order.getOrderNumber()
                    + " liegt kein offener Widerruf mehr vor. Bitte lade die Bestellung neu.");
        }
        shipment.setCarrier(dto.getCarrier());
        shipment.setTrackingNumber(dto.getTrackingNumber());
        shipment.setShippedAt(LocalDateTime.now());
        shipment.setStatus(ShipmentStatus.SHIPPED);
        orderShipmentRepository.save(shipment);

        Order saved = orderRepository.save(shipmentRollup.syncShipmentStatus(order));

        // Best-effort shipment-notification email, dispatched AFTER_COMMIT — never blocks/rolls
        // back the already-committed shipment record.
        publishShipmentConfirmed(order, brand, dto.getCarrier(), dto.getTrackingNumber(), dto.getNote(), withdrawn,
                somethingLeftToShip(order));

        log.info("BrandPartner {} confirmed shipment for their items on order {} via {}",
                brandPartner.getEmail(), order.getOrderNumber(), dto.getCarrier());
        return toBrandScopedDto(saved, brandPartner, loadRelations(List.of(saved)));
    }

    /**
     * The brand's "Nicht versendet" answer to a withdrawal: marks its own open withdrawn items so they
     * can never be shipped. Records the answer only; the admin refunds separately.
     */
    @PreAuthorize("hasRole('BRAND_PARTNER')")
    @Transactional
    public OrderResponseDto confirmWithdrawnNotShipped(Long orderId, User brandPartner) {
        BrandOrder own = lockForBrand(orderId, brandPartner);
        Order order = own.order();
        BrandPartner brand = own.brand();
        assertInShippingWindow(order, "Withdrawn items can only be confirmed as not shipped");
        List<OrderItem> open = openWithdrawnItems(order, brand.getId());
        if (open.isEmpty()) {
            throw new IllegalStateException(
                    "No withdrawn items of yours are waiting for an answer on order " + order.getOrderNumber() + ".");
        }
        LocalDateTime now = LocalDateTime.now();
        open.forEach(item -> item.setNotShippedConfirmedAt(now));
        Order saved = orderRepository.save(shipmentRollup.syncShipmentStatus(order));

        eventPublisher.publishEvent(new WithdrawalNotShippedEvent(
                order.getBuyer().getEmail(), order.getOrderNumber(), brand.getBrandName(), emailLines(open)));

        log.info("BrandPartner {} confirmed withdrawn items on order {} as not shipped",
                brandPartner.getEmail(), order.getOrderNumber());
        return toBrandScopedDto(saved, brandPartner, loadRelations(List.of(saved)));
    }

    private record BrandOrder(Order order, BrandPartner brand) {}

    /** For a brand, an order without its products or never really paid does not exist: same answer as an unknown id. */
    private BrandOrder lockForBrand(Long orderId, User brandPartner) {
        Order order = orderLock.lockFresh(orderId);
        return order.getItems().stream()
                .map(item -> item.getVariant().getProduct())
                .filter(product -> product.getCreator().getId().equals(brandPartner.getId()))
                .findFirst()
                .filter(product -> orderRepository.wasConfirmedPaid(orderId))
                .map(product -> new BrandOrder(order, product.getBrand()))
                .orElseThrow(() -> new OrderNotFoundException("Order not found with id: " + orderId));
    }

    /** This brand's withdrawn items still waiting for its answer. */
    private List<OrderItem> openWithdrawnItems(Order order, Long brandId) {
        if (orderShipmentRepository.brandShipped(order.getId(), brandId)) return List.of();
        Set<Long> withdrawn = withdrawalRepository.findWithdrawnItemIds(order.getId());
        return order.shippableItemsOf(brandId).stream().filter(i -> withdrawn.contains(i.getId())).toList();
    }

    /** A brand that has not shipped still holds items that are neither cancelled nor withdrawn. */
    private boolean somethingLeftToShip(Order order) {
        Set<Long> withdrawn = withdrawalRepository.findWithdrawnItemIds(order.getId());
        return order.getItems().stream()
                .filter(i -> i.isShippable() && !withdrawn.contains(i.getId()))
                .map(OrderItem::getBrandId).distinct()
                .anyMatch(brandId -> !orderShipmentRepository.brandShipped(order.getId(), brandId));
    }

    private List<OrderItemLine> emailLines(List<OrderItem> items) {
        return items.stream()
                .map(item -> new OrderItemLine(item.getProductSnapshotName(),
                        item.getVariantSnapshotColor(), item.getVariantSnapshotSize(),
                        item.getQuantity(), null,
                        mediaUrlResolver.resolve(item.getVariantSnapshotImageKey())))
                .toList();
    }

    /**
     * Per-brand shipping-problem report — same fix as {@link #confirmShipment}: no longer flips the
     * whole order to SHIPPING_PROBLEM (which would also have blocked every OTHER brand's
     * confirmShipment, since that used to require the whole order still be PAID). Sets this brand's
     * own {@link OrderShipment} row to PROBLEM and {@link Order#isShippingProblem()} for admin
     * visibility — {@link Order#getStatus()} itself stays the honest per-brand rollup, never faked
     * into SHIPPING_PROBLEM for brands whose own shipment is unaffected.
     */
    @PreAuthorize("hasRole('BRAND_PARTNER')")
    @Transactional
    public OrderResponseDto reportShippingProblem(Long orderId, ShippingProblemDto dto, User brandPartner) {
        BrandOrder own = lockForBrand(orderId, brandPartner);
        Order order = own.order();
        BrandPartner brand = own.brand();
        shipmentRollup.assertBrandHasActiveItems(order, brand);

        OrderShipment shipment = resolveOrCreateShipment(order, brand);
        if (shipment.getStatus() == ShipmentStatus.SHIPPED) {
            throw new IllegalStateException(
                    "Your items on order " + order.getOrderNumber() + " were already shipped — cannot report a problem.");
        }
        assertInShippingWindow(order, "Shipping problems can only be reported");
        shipment.setStatus(ShipmentStatus.PROBLEM);
        shipment.setProblemDescription(dto.getDescription());
        shipment.setProblemReportedAt(LocalDateTime.now());
        shipment.setProblemReportedBy(brandPartner.getEmail());
        orderShipmentRepository.save(shipment);

        order.setShippingProblem(true);
        Order saved = orderRepository.save(shipmentRollup.syncShipmentStatus(order));

        log.warn("BrandPartner {} reported a shipping problem for their items on order {}: {}",
                brandPartner.getEmail(), order.getOrderNumber(), dto.getDescription());
        eventPublisher.publishEvent(new ShippingProblemReportedEvent(
                order.getOrderNumber(), brand.getBrandName(), dto.getDescription()));
        return toBrandScopedDto(saved, brandPartner, loadRelations(List.of(saved)));
    }

    /**
     * Tells the buyer that one brand's parcel is on its way. Every path that moves an
     * {@link OrderShipment} to SHIPPED publishes through here — the brand's own
     * {@link #confirmShipment} and the admin's order-wide override in
     * {@link #bulkMarkAllBrandsShipped} — so whether the customer hears about a dispatch no longer
     * depends on which of the two recorded it.
     *
     * <p>{@code carrier}/{@code trackingNumber} are null on the admin path, which has neither to
     * offer; {@link ShipmentConfirmedEmailListener} renders that case explicitly instead of
     * printing "null" at the customer.
     *
     * <p>{@code withdrawn} items get return instructions instead of a place in the shipping mail.
     */
    private void publishShipmentConfirmed(Order order, BrandPartner brand,
                                          String carrier, String trackingNumber, String note,
                                          List<OrderItem> withdrawn, boolean moreToShip) {
        if (!withdrawn.isEmpty()) {
            BrandReturnAddress address = BrandReturnAddress.of(brand);
            eventPublisher.publishEvent(new WithdrawnItemsShippedEvent(
                    order.getBuyer().getEmail(), order.getOrderNumber(), brand.getBrandName(),
                    carrier, trackingNumber, emailLines(withdrawn),
                    address.isRoutable() ? address.formatted() : null));
        }
        List<OrderItem> rest = order.shippableItemsOf(brand.getId()).stream()
                .filter(i -> !withdrawn.contains(i)).toList();
        if (rest.isEmpty()) return;
        eventPublisher.publishEvent(new ShipmentConfirmedEvent(
                order.getBuyer().getEmail(),
                order.getOrderNumber(),
                brand.getBrandName(),
                carrier,
                trackingNumber,
                note,
                moreToShip,
                // Only THIS brand's articles: the mail describes one parcel, and listing the whole
                // order would tell the customer that items still sitting at another brand are on
                // their way.
                emailLines(rest)));
    }

    // ===== Payment webhook (no role check — called server-to-server after amount verified) =====

    /** Leads an order's cancellation note while a captured payment still has to go back to the customer. */
    static final String REFUND_REQUIRED = "REFUND_REQUIRED";
    /** Replaces {@link #REFUND_REQUIRED} once the automatic refund has gone through at the provider. */
    static final String AUTO_REFUNDED = "AUTO_REFUNDED";

    /**
     * Applies a provider-verified "paid" to the order. Two outcomes:
     * <ul>
     *   <li>PENDING with stock for every line → PAID, ledger booked, confirmation mail.</li>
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
        PaymentConfirmation result = transactionTemplate.execute(status -> applyWebhookPayment(orderId));
        if (result == PaymentConfirmation.REFUND_REQUIRED) {
            refundPaymentForCancelledOrder(orderId);
        }
        return result;
    }

    private PaymentConfirmation applyWebhookPayment(Long orderId) {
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

        sendOrderConfirmationEmail(order, shippingSnapshots);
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
        paymentRepository.save(payment);

        order.prependCancellationNote(REFUND_REQUIRED + ": payment captured after the order was cancelled.");
        orderRepository.save(order);

        log.error("REFUND_REQUIRED: order {} — payment {} captured after the order was cancelled."
                + " Refunding automatically.", order.getOrderNumber(), payment.getTransactionId());
        publishLatePaymentRefund(order, "Die Bestellung war zu diesem Zeitpunkt bereits storniert.");
        return PaymentConfirmation.REFUND_REQUIRED;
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
                || payment.getStatus() != PaymentStatus.PAID || payment.getTransactionId() == null) {
            log.error("REFUND_REQUIRED: order {} — automatic refund skipped, payment not refundable."
                    + " Refund manually in Mollie.", orderId);
            return;
        }

        String refundId = sendAutomaticRefund(order, payment);
        if (refundId == null) return;

        try {
            transactionTemplate.executeWithoutResult(status -> {
                Order locked = orderLock.lockFresh(orderId);
                paymentRepository.findByOrderId(orderId).ifPresent(p -> {
                    p.setStatus(PaymentStatus.REFUNDED);
                    paymentRepository.save(p);
                });
                String note = locked.getCancellationNote() == null ? AUTO_REFUNDED + " " + refundId
                        : locked.getCancellationNote().replaceFirst(REFUND_REQUIRED, AUTO_REFUNDED + " " + refundId);
                locked.setCancellationNote(Order.truncateCancellationNote(note));
                locked.setRefundTransactionId(refundId);
                orderRepository.save(locked);
            });
        } catch (Exception e) {
            // The money has gone back — only our record of it failed. Loud, distinct marker: an admin
            // must mark this refund as done, NOT issue a second one.
            log.error("REFUND_RECORDING_FAILED: order {} — refund {} succeeded at the provider but was not"
                    + " recorded: {}", order.getOrderNumber(), refundId, e.getMessage());
            return;
        }

        log.info("Webhook: order {} — captured payment {} refunded automatically (refund {})",
                order.getOrderNumber(), payment.getTransactionId(), refundId);
    }

    /** The refund id, also when only Mollie's answer was lost. Null: the admin was alerted. */
    private String sendAutomaticRefund(Order order, Payment payment) {
        String claimKey = PaymentAlertService.AUTO_REFUND_KEY + order.getOrderNumber();
        try {
            String refundId = paymentProvider.refundPayment(new RefundCommand(
                    payment.getTransactionId(),
                    payment.getAmount(),
                    "Automatic refund: payment received for cancelled order " + order.getOrderNumber(),
                    claimKey,
                    Map.of("claimKey", claimKey))).refundId();
            if (refundId == null || refundId.isBlank()) {
                throw new PaymentException("the provider returned no refund id");
            }
            return refundId;
        } catch (PaymentRejectedException e) {
            log.error("REFUND_REQUIRED: order {} — automatic refund of payment {} FAILED, refund manually in Mollie: {}",
                    order.getOrderNumber(), payment.getTransactionId(), e.getMessage());
            paymentAlertService.refundFailed(order, payment.getTransactionId(), payment.getAmount());
            return null;
        } catch (Exception e) {
            log.error("REFUND_REQUIRED: order {} — outcome of the automatic refund of payment {} is unknown, asking Mollie: {}",
                    order.getOrderNumber(), payment.getTransactionId(), e.getMessage());
            return paymentAlertService.findRefundOrAlert(order, payment, claimKey);
        }
    }

    /**
     * Publishes a confirmation event once payment is captured. Sent from the webhook path only
     * (not {@code CheckoutService.createOrder}) — that's the point where money has actually changed hands, not
     * just where a Mollie payment intent was opened. The actual send happens AFTER_COMMIT in
     * {@link OrderConfirmationEmailListener} so an SMTP failure can never roll back the
     * already-committed PENDING → PAID transition (see that class for the best-effort contract).
     */
    private void sendOrderConfirmationEmail(Order order, List<OrderShippingSnapshot> shippingSnapshots) {
        List<OrderItemLine> items = order.getItems().stream()
                .map(item -> new OrderItemLine(item.getProductSnapshotName(),
                        item.getVariantSnapshotColor(), item.getVariantSnapshotSize(),
                        item.getQuantity(), item.getLineTotal(),
                        mediaUrlResolver.resolve(item.getVariantSnapshotImageKey())))
                .toList();

        ShippingAddress addr = order.getShippingAddress();
        String addressBlock = addr == null ? "" :
                addr.getFirstName() + " " + addr.getLastName() + "\n"
                + addr.getStreet() + " " + addr.getHouseNumber() + "\n"
                + (addr.getAddressLine2() != null && !addr.getAddressLine2().isBlank()
                        ? addr.getAddressLine2() + "\n" : "")
                + addr.getPostalCode() + " " + addr.getCity() + "\n"
                + addr.getCountry();

        // Per-brand breakdown only when there's more than one shipping line — a single-brand
        // order's shipping is already fully explained by the one shippingTotal figure.
        List<OrderConfirmationEvent.ShippingLine> shippingBreakdown = List.of();
        if (shippingSnapshots.size() > 1) {
            Map<Long, String> brandNames = brandPartnerRepository
                    .findAllById(shippingSnapshots.stream().map(OrderShippingSnapshot::getBrandPartnerId).toList())
                    .stream()
                    .collect(Collectors.toMap(BrandPartner::getId, BrandPartner::getBrandName));
            shippingBreakdown = shippingSnapshots.stream()
                    .map(s -> new OrderConfirmationEvent.ShippingLine(
                            brandNames.getOrDefault(s.getBrandPartnerId(), "Marke"), s.getAmount(), s.getCurrency()))
                    .toList();
        }

        eventPublisher.publishEvent(new OrderConfirmationEvent(
                order.getBuyer().getEmail(),
                order.getOrderNumber(),
                order.getCreatedAt(),
                items,
                order.getSubtotal(),
                order.getShippingTotal(),
                shippingBreakdown,
                order.getDiscountAmount(),
                order.getTotal(),
                order.getCurrency(),
                addressBlock));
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

    // ===== Admin: forward flow =====

    @Transactional(readOnly = true)
    @PreAuthorize("hasRole('ADMIN')")
    public Page<OrderResponseDto> getAllOrders(Pageable pageable) {
        Page<Order> page = orderRepository.findAllByOrderByCreatedAtDesc(pageable);
        OrderRelations relations = loadRelations(page.getContent());
        return page.map(order -> toDto(order, relations));
    }

    @Transactional(readOnly = true)
    @PreAuthorize("hasRole('ADMIN')")
    public Page<OrderResponseDto> getOrdersByStatus(OrderStatus status, Pageable pageable) {
        Page<Order> page = orderRepository.findByStatus(status, pageable);
        OrderRelations relations = loadRelations(page.getContent());
        return page.map(order -> toDto(order, relations));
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
            return withPaymentId(OrderResponseDto.from(order, mediaUrlResolver), order.getId());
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
            assertCancelNotStuck(order);
            bulkMarkAllBrandsShipped(order);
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

        if (newStatus == OrderStatus.DELIVERED) openWithdrawalReturns(saved);

        // Record ledger entries for admin-forced payment confirmation.
        if (newStatus == OrderStatus.PAID && current == OrderStatus.PENDING) {
            ledgerService.recordOrderPayment(saved);
            ledgerService.recordShippingRevenue(saved,
                    orderShippingSnapshotRepository.findByOrderIdOrderByIdAsc(saved.getId()));
            founderNoteService.schedule(saved);
        }

        return withPaymentId(OrderResponseDto.from(saved, mediaUrlResolver), saved.getId());
    }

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
        paymentRepository.findByOrderId(orderId).ifPresent(paymentAlertService::askBeforeRefund);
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
        try {
            String refundId = paymentProvider.refundPayment(new RefundCommand(
                    pre.transactionId(),
                    pre.amount(),
                    "Admin cancellation of order " + pre.orderNumber(),
                    pre.claimKey(),
                    Map.of("claimKey", pre.claimKey()))).refundId();
            if (refundId == null || refundId.isBlank()) {
                throw new PaymentException("the provider returned no refund id");
            }
            return refundId;
        } catch (PaymentRejectedException e) {   // also a rate limit: Mollie created nothing
            log.error("Admin cancel: refund REJECTED for order {} — order NOT cancelled: {}",
                    pre.orderNumber(), e.getMessage());
            try {
                transactionTemplate.executeWithoutResult(s -> releaseCancellation(orderLock.lockFresh(orderId)));
            } catch (RuntimeException releaseFailure) {
                log.error("CANCEL_RELEASE_FAILED: order {} — reconcile it with RELEASE: {}",
                        pre.orderNumber(), releaseFailure.getMessage());
            }
            throw new PaymentException("Refund failed at the payment provider — the order was NOT "
                    + "cancelled. Please retry: " + e.getMessage(), e);
        } catch (RuntimeException e) {
            log.error("CANCEL_AMBIGUOUS: order {} — refund outcome unknown, order NOT cancelled: {}",
                    pre.orderNumber(), e.getMessage());
            throw new PaymentException("Das Ergebnis der Erstattung ist unklar. Die Bestellung ist noch nicht storniert. "
                    + "Bitte in Mollie prüfen, ob das Geld zurückgegangen ist, und nach "
                    + OrderItem.STUCK_AFTER.toMinutes() + " Minuten die Stornierung klären", e);
        }
    }

    /**
     * Closes a stuck claim by an admin's explicit decision. RECORD finishes the cancellation with the refund
     * found at Mollie, RELEASE undoes the claim once Mollie confirmed that no refund exists.
     */
    @PreAuthorize("hasRole('ADMIN')")
    public OrderResponseDto reconcileCancel(Long orderId, ReconcileOrderCancelDto dto, User admin) {
        boolean record = dto.action() == ReconcileOrderCancelDto.Action.RECORD;
        if (record && (dto.refundId() == null || dto.refundId().isBlank())) {
            throw new IllegalArgumentException("RECORD needs the refund id from Mollie.");
        }
        // ask Mollie outside the transaction, then re-check the claim under the lock
        CancelPreflight claim = transactionTemplate.execute(s -> {
            Order order = lockStuckCancel(orderId);
            return paidPreflight(order, paymentRepository.findByOrderId(orderId).orElseThrow());
        });
        CancelOutcome outcome;
        if (record) {
            RefundVerifier.verify(paymentProvider, claim.transactionId(), claim.amount(), dto.refundId());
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
            RefundVerifier.assertNoneExists(paymentProvider, claim.transactionId(), claim.claimKey());
            outcome = transactionTemplate.execute(s -> {
                Order order = releaseCancellation(lockStuckCancel(orderId));
                return CancelOutcome.done(withPaymentId(OrderResponseDto.from(order, mediaUrlResolver), orderId));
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
                    + "Das geht erst nach " + OrderItem.STUCK_AFTER.toMinutes() + " Minuten");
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
                order.cancelClaimKey());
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
        paymentAlertService.assertWithinPayment(order, payment, payment.getAmount().add(
                PaymentRefundStatus.refundedSoFar(order, returnOrderRepository.findClaimedByOrderId(orderId),
                        r -> true, orderShippingSnapshotRepository)), BigDecimal.ZERO);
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
        return CancelOutcome.done(withPaymentId(OrderResponseDto.from(order, mediaUrlResolver), order.getId()));
    }

    // ===== Admin: return flow =====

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
        return toDto(saved);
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
        return by == ReceivedBy.BRAND ? toBrandScopedDto(saved, actor, loadRelations(List.of(saved))) : toDto(saved);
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
        return toBrandScopedDto(order, brandPartner, loadRelations(List.of(order)));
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

    // ===== Private helpers =====

    private void restoreVariantStock(Order order) {
        for (OrderItem item : order.getItems()) {
            productVariantRepository.restoreStock(item.getVariant().getId(), item.getQuantity());
        }
    }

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
     * {@link #updateOrderStatus} — a brand's own {@link #reportShippingProblem} never sets them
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

    /** Finds this brand's existing shipment row on the order, or a new unsaved one defaulted to
     *  AWAITING_SHIPMENT — callers set fields and save. Never more than one row per (order, brand);
     *  the DB unique index (V27) backs that up. */
    private OrderShipment resolveOrCreateShipment(Order order, BrandPartner brand) {
        return orderShipmentRepository.findByOrder_IdAndBrand_Id(order.getId(), brand.getId())
                .orElseGet(() -> OrderShipment.awaiting(order, brand));
    }

    /**
     * A brand may only record shipment progress while the order is genuinely awaiting dispatch:
     * PAID, or PARTIALLY_SHIPPED because another brand already shipped. Deliberately NOT a bare
     * {@code == PAID} check — that was the pre-per-brand-shipment guard, and once one brand ships,
     * the order legitimately sits at PARTIALLY_SHIPPED while its remaining brands still need to
     * ship. Widening it to "any shipping-phase status" is what this replaces; dropping it entirely
     * (as an earlier revision did) let a brand mark items shipped on an unpaid PENDING order — and
     * send the customer a dispatch email for an order nobody had paid for.
     */
    private void assertInShippingWindow(Order order, String action) {
        OrderStatus status = order.getStatus();
        if (status != OrderStatus.PAID && status != OrderStatus.PARTIALLY_SHIPPED) {
            throw new IllegalStateException(
                    action + " for a paid order awaiting dispatch. Current status: " + status);
        }
    }

    /**
     * The customer may have the money back already. In the first minutes a parcel may still be confirmed:
     * persistCancellation then records the refund without cancelling the order.
     */
    private static void assertCancelNotStuck(Order order) {
        if (order.isCancelClaimStuck(LocalDateTime.now())) {
            throw new IllegalStateException(
                    "Diese Bestellung wird gerade storniert. Bitte nicht versenden, bis Enunas das geklärt hat");
        }
    }

    /**
     * Admin's order-wide SHIPPED override (the documented fallback in {@link #updateOrderStatus} —
     * brands normally ship individually via {@link #confirmShipment}). Upserts a SHIPPED
     * {@link OrderShipment} row for every brand on the order that hasn't already recorded one, so
     * the per-brand shipments list stays consistent with {@code Order.status} instead of silently
     * showing "not shipped yet" under an order the admin just marked SHIPPED.
     *
     * <p>The {@link BrandPartner} to attach is read straight off the order's own items rather than
     * looked back up by the id they expose. That lookup needed an {@code orElse(null)} skip for a
     * brand it couldn't resolve — a branch that would silently leave one brand un-shipped under a
     * SHIPPED order, and that was unreachable anyway, since the id came from that very entity a
     * line earlier.
     *
     * <p>Each brand this actually force-ships also gets a buyer notification, exactly as if it had
     * confirmed the shipment itself. Without that, an admin resolving a stalled brand left the
     * customer with an order reading SHIPPED and no mail ever sent for that part of it.
     */
    private void bulkMarkAllBrandsShipped(Order order) {
        Map<Long, OrderShipment> existing = orderShipmentRepository.findByOrder_IdOrderByIdAsc(order.getId())
                .stream()
                .collect(Collectors.toMap(s -> s.getBrand().getId(), s -> s));

        for (Map.Entry<Long, BrandPartner> entry : shipmentRollup.brandsOnOrder(order).entrySet()) {
            OrderShipment shipment = existing.get(entry.getKey());
            if (shipment == null) {
                shipment = OrderShipment.awaiting(order, entry.getValue());
            }
            if (shipment.getStatus() != ShipmentStatus.SHIPPED) {
                List<OrderItem> withdrawn = openWithdrawnItems(order, entry.getKey());
                shipment.setStatus(ShipmentStatus.SHIPPED);
                shipment.setShippedAt(LocalDateTime.now());
                orderShipmentRepository.save(shipment);
                // Only rows this call actually transitions. A brand that had already shipped got
                // its dispatch mail from confirmShipment and must not be told a second time; a
                // brand force-shipped here has had no mail at all, which is the gap this closes.
                // false = nothing more to come: every brand ships in this call.
                publishShipmentConfirmed(order, entry.getValue(),
                        shipment.getCarrier(), shipment.getTrackingNumber(), null, withdrawn, false);
            }
        }
    }

    private Order findById(Long id) {
        return orderRepository.findById(id)
                .orElseThrow(() -> new OrderNotFoundException("Order not found with id: " + id));
    }

    @Transactional(readOnly = true)
    public OrderResponseDto getOrderById(Long orderId) {
        return toDto(findById(orderId));
    }

    private String generateReturnNumber() {
        return OrderNumbers.generate("RET", c -> returnOrderRepository.findByReturnNumber(c).isPresent());
    }

    /**
     * The three side tables every order DTO needs — shipping snapshots, per-brand shipments and
     * per-brand returns — pre-grouped by order id. Both mappers read only from here, so a page of
     * N orders costs a fixed 2-3 queries instead of 2-3 per order (a 20-order list page was 40-60
     * round trips). Single-order callers pass {@code loadRelations(List.of(order))}, which issues
     * exactly the same queries the mappers used to issue inline.
     */
    private record OrderRelations(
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
    private OrderRelations loadRelations(List<Order> orders) {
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

    private OrderResponseDto toDto(Order order) {
        return toDto(order, loadRelations(List.of(order)));
    }

    /**
     * Attaches the provider payment id to a DTO built by the plain {@code OrderResponseDto.from}
     * mappers, which know nothing about payments. One extra lookup, and only on the single-order
     * admin paths — page responses go through {@link #loadRelations}, which batches it.
     */
    private OrderResponseDto withPaymentId(OrderResponseDto dto, Long orderId) {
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
    private OrderResponseDto toDto(Order order, OrderRelations relations) {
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
    private OrderResponseDto toBrandScopedDto(Order order, User brandPartner, OrderRelations relations) {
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
