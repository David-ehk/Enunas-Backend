package com.enunas.backend.order;

import com.enunas.backend.brandpartner.BrandPartner;
import com.enunas.backend.brandpartner.BrandReturnAddress;
import com.enunas.backend.exception.OrderNotFoundException;
import com.enunas.backend.order.dto.OrderResponseDto;
import com.enunas.backend.order.dto.ShipmentConfirmationDto;
import com.enunas.backend.order.dto.ShippingProblemDto;
import com.enunas.backend.media.storage.MediaUrlResolver;
import com.enunas.backend.user.User;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import com.enunas.backend.withdrawal.WithdrawalDeclarationRepository;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;

/** What a brand does with its part of an order: ship it, answer a withdrawal, report a problem. */
@Slf4j
@Service
@RequiredArgsConstructor
public class ShipmentService {

    private final OrderRepository orderRepository;
    private final ApplicationEventPublisher eventPublisher;
    private final OrderShipmentRepository orderShipmentRepository;
    private final OrderLock orderLock;
    private final OrderShipmentRollup shipmentRollup;
    private final MediaUrlResolver mediaUrlResolver;
    private final WithdrawalDeclarationRepository withdrawalRepository;
    private final OrderDtoMapper mapper;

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
        // Read before the shipment changes: once it is SHIPPED nothing counts as open any more.
        List<OrderItem> withdrawn = fulfilment(order).openWithdrawn(brand.getId());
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
                fulfilment(order).leftToShip());

        log.info("BrandPartner {} confirmed shipment for their items on order {} via {}",
                brandPartner.getEmail(), order.getOrderNumber(), dto.getCarrier());
        return mapper.toBrandScopedDto(saved, brandPartner, mapper.loadRelations(List.of(saved)));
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
        List<OrderItem> open = fulfilment(order).openWithdrawn(brand.getId());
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
        return mapper.toBrandScopedDto(saved, brandPartner, mapper.loadRelations(List.of(saved)));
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

    private OrderFulfilment fulfilment(Order order) {
        return OrderFulfilment.of(order, withdrawalRepository.findWithdrawnItemIds(order.getId()),
                orderShipmentRepository.findByOrder_IdOrderByIdAsc(order.getId()));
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
        return mapper.toBrandScopedDto(saved, brandPartner, mapper.loadRelations(List.of(saved)));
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
     * Admin's order-wide SHIPPED override (the documented fallback in {@link OrderService#updateOrderStatus} —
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
    void bulkMarkAllBrandsShipped(Order order) {
        Map<Long, OrderShipment> existing = orderShipmentRepository.findByOrder_IdOrderByIdAsc(order.getId())
                .stream()
                .collect(Collectors.toMap(s -> s.getBrand().getId(), s -> s));

        for (Map.Entry<Long, BrandPartner> entry : shipmentRollup.brandsOnOrder(order).entrySet()) {
            OrderShipment shipment = existing.get(entry.getKey());
            if (shipment == null) {
                shipment = OrderShipment.awaiting(order, entry.getValue());
            }
            if (shipment.getStatus() != ShipmentStatus.SHIPPED) {
                List<OrderItem> withdrawn = fulfilment(order).openWithdrawn(entry.getKey());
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
}
