package com.enunas.backend.order;

import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.List;

/**
 * Published inside {@code OrderService.confirmPaymentByWebhook}'s transaction, right after the
 * order is marked PAID; handled AFTER_COMMIT so a mail failure can never roll back an
 * already-captured payment — same pattern as {@link RefundCompletedEvent} /
 * {@link ReturnApprovedEvent}. Carries a pre-formatted snapshot (not the {@link Order} entity)
 * because the listener runs after the transaction — and the session — that loaded it are closed.
 */
public record OrderConfirmationEvent(
        String buyerEmail,
        String orderNumber,
        // UTC, like every stored time. The payment can come days after the order.
        LocalDateTime orderedAt,
        List<OrderItemLine> items,
        BigDecimal subtotal,
        BigDecimal shippingTotal,
        List<ShippingLine> shippingBreakdown,
        BigDecimal discountAmount,
        BigDecimal total,
        String currency,
        String shippingAddressBlock
) {
    /** What one brand charges for shipping; only listed when more than one brand ships. */
    public record ShippingLine(String brandName, BigDecimal amount, String currency) {}
}
