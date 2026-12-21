package com.enunas.backend.order;

import com.enunas.backend.discount.DiscountApplication;
import com.enunas.backend.order.dto.ShippingAddressDto;
import com.enunas.backend.shipping.ShippingCostResult;
import com.enunas.backend.upsell.UpsellOfferService;

import java.math.BigDecimal;
import java.util.List;

/**
 * In-memory result of pricing a cart — shared by {@link CheckoutService#createOrder} (which
 * persists it) and {@link CheckoutService#previewOrder} (which doesn't). Keeping both on this single
 * computation path guarantees the checkout preview and the actual Mollie charge can never drift.
 */
public record OrderPricingDraft(
        List<OrderItem> orderItems,
        BigDecimal subtotal,
        DiscountApplication discount,
        BigDecimal discountAmount,
        List<ShippingLine> shippingLines,
        BigDecimal shippingTotal,
        BigDecimal total,
        ShippingAddressDto resolvedAddress,
        String currency,
        /** Null when no offer was requested; a rejection only survives into a preview. */
        UpsellOfferService.Outcome upsell
) {
    public record ShippingLine(Long brandId, String brandName, ShippingCostResult result) {}

    /** The redeemed offer, or null when none was requested or it was rejected. */
    public Long upsellOfferId() {
        return upsell != null ? upsell.offerId() : null;
    }
}
