package com.enunas.backend.order;

import java.util.List;

/**
 * Published when items the customer had already withdrawn are recorded as shipped, once per brand.
 * {@code carrier}/{@code trackingNumber} are null on the admin path; {@code returnAddress} is null
 * when the brand has no routable return address.
 */
public record WithdrawnItemsShippedEvent(
        String buyerEmail,
        String orderNumber,
        String brandName,
        String carrier,
        String trackingNumber,
        List<OrderItemLine> items,
        String returnAddress
) {
}
