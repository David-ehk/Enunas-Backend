package com.enunas.backend.order;

import java.math.BigDecimal;

/**
 * One order line as shown to the customer in the shipment-confirmation email ({@link ShipmentConfirmedEvent})
 * — product name, chosen color/size, quantity and the product image URL. {@code lineTotal} is null
 * there — a shipment mail describes what's in the parcel, not what was paid for it.
 *
 * <p>Replaces what used to be a pre-formatted {@code List<String>} on the event: the display
 * string ("2x Product (Color, Size) – €X") was built once, at publish time, which meant the plain
 * text email was the only shape its items could ever take. Carrying the fields separately lets the
 * listener render its own layout.
 */
public record OrderItemLine(
        String productName,
        String color,
        String size,
        int quantity,
        BigDecimal lineTotal,
        String imageUrl
) {}
