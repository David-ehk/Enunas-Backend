package com.enunas.backend.order;

import java.util.List;

/** Published when a brand confirms that withdrawn items were never shipped. No money has moved yet. */
public record WithdrawalNotShippedEvent(
        String buyerEmail,
        String orderNumber,
        String brandName,
        // Only the items this answer confirmed; lineTotal is null.
        List<OrderItemLine> items
) {
}
