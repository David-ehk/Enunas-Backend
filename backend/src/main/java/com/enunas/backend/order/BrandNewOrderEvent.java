package com.enunas.backend.order;

import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.List;

/**
 * One brand's share of a newly paid order — published once per brand (so a multi-brand order
 * notifies each brand about its own items only), AFTER_COMMIT like {@link ShipmentConfirmedEvent}.
 * Only published when the brand has {@code notifyNewOrders} on and has an address to write to.
 */
public record BrandNewOrderEvent(
        String to,
        String brandName,
        String orderNumber,
        // UTC, like every stored time. The payment can come days after the order.
        LocalDateTime orderedAt,
        List<Line> lines,
        BigDecimal sales,
        BigDecimal commission,
        BigDecimal payout,
        String currency,
        String shippingAddressBlock
) {
    public record Line(String productName, String color, String size, String sku, int quantity, BigDecimal lineTotal,
                       String imageUrl) {}
}
