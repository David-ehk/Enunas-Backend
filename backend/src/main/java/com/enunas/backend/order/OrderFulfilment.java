package com.enunas.backend.order;

import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;

/**
 * Which items of an order are withdrawn, shipped or still to ship, as of the moment it is built: a shipment
 * saved later is not in it.
 */
record OrderFulfilment(Order order, Set<Long> withdrawnItemIds, Set<Long> shippedBrandIds) {

    static OrderFulfilment of(Order order, Set<Long> withdrawnItemIds, List<OrderShipment> shipments) {
        return new OrderFulfilment(order, withdrawnItemIds, shipments.stream()
                .filter(s -> s.getStatus() == ShipmentStatus.SHIPPED)
                .map(s -> s.getBrand().getId()).collect(Collectors.toSet()));
    }

    /** This brand's withdrawn items still waiting for its answer; none once its parcel has left. */
    List<OrderItem> openWithdrawn(Long brandId) {
        if (shippedBrandIds.contains(brandId)) return List.of();
        return order.shippableItemsOf(brandId).stream().filter(this::isWithdrawn).toList();
    }

    /** Items that are neither cancelled nor withdrawn, shipped or not. */
    List<OrderItem> notWithdrawn() {
        return order.getItems().stream().filter(i -> i.isShippable() && !isWithdrawn(i)).toList();
    }

    /** A brand that has not shipped still holds items that are neither cancelled nor withdrawn. */
    boolean leftToShip() {
        return notWithdrawn().stream().anyMatch(i -> !shippedBrandIds.contains(i.getBrandId()));
    }

    /** Withdrawn items that are not fully on a return yet. */
    List<OrderItem> withdrawnNotReturned(Map<Long, Integer> returnedUnits) {
        return order.getItems().stream()
                .filter(i -> isWithdrawn(i) && i.isShippable()
                        && returnedUnits.getOrDefault(i.getId(), 0) < i.getQuantity()).toList();
    }

    private boolean isWithdrawn(OrderItem item) {
        return withdrawnItemIds.contains(item.getId());
    }
}
