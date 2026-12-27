package com.enunas.backend.order.dto;

import com.enunas.backend.discount.DiscountType;
import com.enunas.backend.media.storage.MediaUrlResolver;
import com.enunas.backend.order.CancelReason;
import com.enunas.backend.order.Order;
import com.enunas.backend.order.OrderStatus;
import com.enunas.backend.order.ReturnOrder;
import com.enunas.backend.order.ShippingAddress;
import lombok.Builder;
import lombok.Getter;

import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.List;

@Getter
@Builder(toBuilder = true)
public class OrderResponseDto {

    private Long id;
    private String orderNumber;
    private Long buyerId;
    private String buyerEmail;
    private OrderStatus status;
    private ShippingAddress shippingAddress;
    private List<OrderItemResponseDto> items;
    private BigDecimal subtotal;
    private BigDecimal shippingTotal;
    /** Per-brand shipping charge for this order. Empty for orders created before this feature —
     * they carry no snapshot rows and remain fully readable; {@code shippingTotal} stays 0 for them. */
    private List<ShippingSnapshotDto> shippingSnapshots;
    /** Per-brand shipment progress — one entry per brand on the order, populated by OrderDtoMapper
     * (not here — same reason shippingSnapshots isn't set in {@link #from}: it needs a repository
     * query). Empty for orders placed before this feature; nothing shipped yet also shows empty. */
    private List<OrderShipmentDto> shipments;
    /** True if ANY brand on this order has ever reported a shipping problem — independent of
     * {@code status}, which stays an honest per-brand rollup. See {@code Order.shippingProblem}. */
    private Boolean hasShippingProblem;
    private BigDecimal total;
    private String currency;
    private String discountCode;
    private DiscountType discountType;
    private BigDecimal discountPercent;
    private BigDecimal discountAmount;
    private Long upsellOfferId;
    /** The upsell line discount (gross); null when the order didn't redeem an offer. */
    private BigDecimal upsellDiscountAmount;
    /** Admin only; null when the order didn't redeem an offer. */
    private UpsellMargin upsellMargin;
    private String notes;
    private String checkoutUrl;

    /**
     * The payment provider's own id for this order's payment — Mollie's {@code tr_...} — copied from
     * {@code Payment.transactionId}. It is what reconciles an order against the Mollie dashboard,
     * a bank statement or a support ticket, and there was previously no way to get from an order to
     * its Mollie payment through the API at all.
     *
     * <p>Null until the payment row exists and the provider has issued an id, and null on orders
     * that never had one. Deliberately separate from {@link #orderNumber}: that is assigned at order
     * creation, before any payment exists, and must stay stable — it is on invoices and in the
     * customer's inbox — whereas a retried payment gets a fresh provider id.
     */
    private String molliePaymentId;

    /** Why an admin cancelled. Null unless the order is CANCELLED. */
    private CancelReason cancellationReason;

    /** Admin only: since when a whole-order cancellation waits for its refund. Null when none is open. */
    private LocalDateTime cancelClaimedAt;

    /** Mollie refund id if the cancellation refunded a captured payment. */
    private String refundTransactionId;

    /**
     * When the payment provider confirmed the customer's money was captured — copied from
     * {@code Payment.paidAt}. Null means nothing was ever charged.
     *
     * <p>This, not {@link #status}, is what answers "was the customer charged?". CANCELLED alone
     * cannot: an admin can cancel a PAID order, and a payment can land after an order was already
     * cancelled (see {@code PaymentConfirmationService.confirmPaymentByWebhook}). In both cases the order is
     * CANCELLED and money was taken, so a client that reads CANCELLED as "nothing charged" tells the
     * customer something false.
     */
    private LocalDateTime paidAt;

    /**
     * True while the order is PENDING because the customer chose bank transfer and the money has not
     * arrived: it may take days and the order is not cancelled after 30 minutes. False otherwise.
     * Follows Mollie's last answer, so it can lag behind a choice made on Mollie's page. Null where
     * payment data is not part of the response (brand view, answer to placing the order).
     */
    private Boolean awaitingBankTransfer;
    private LocalDateTime createdAt;
    private LocalDateTime updatedAt;

    /**
     * Every return on this order — one per brand. Present as soon as a return is requested, so the
     * customer never has to wait for admin approval (or an email) to learn where to ship goods.
     */
    private List<ReturnSummaryDto> returns;

    // Legacy single-return fields. Populated ONLY when the order has exactly one return, so
    // existing single-brand clients keep working; null on a multi-brand return, where no single
    // value can be correct. Read `returns` instead.
    @Deprecated private String returnNumber;
    @Deprecated private String returnReason;
    @Deprecated private String returnDescription;
    @Deprecated private LocalDateTime returnRequestedAt;
    @Deprecated private String returnShipToAddress;

    public static OrderResponseDto from(Order order, MediaUrlResolver resolver) {
        return OrderResponseDto.builder()
                .id(order.getId())
                .orderNumber(order.getOrderNumber())
                .buyerId(order.getBuyer().getId())
                .buyerEmail(order.getBuyer().getEmail())
                .status(order.getStatus())
                .shippingAddress(order.getShippingAddress())
                .items(order.getItems().stream()
                        .map(item -> OrderItemResponseDto.withRefundDetails(item, resolver))
                        .toList())
                .subtotal(order.getSubtotal())
                .shippingTotal(order.getShippingTotal())
                .total(order.getTotal())
                .currency(order.getCurrency())
                .discountCode(order.getDiscountCode())
                .discountType(order.getDiscountType())
                .discountPercent(order.getDiscountPercent())
                .discountAmount(order.getDiscountAmount())
                .upsellOfferId(order.getUpsellOfferId())
                .upsellDiscountAmount(order.getUpsellOfferId() != null ? order.getDiscountAmount() : null)
                .notes(order.getNotes())
                .hasShippingProblem(order.isShippingProblem())
                .cancellationReason(order.getCancelClaimedAt() == null ? order.getCancellationReason() : null)
                .cancelClaimedAt(order.getCancelClaimedAt())
                .refundTransactionId(order.getRefundTransactionId())
                .createdAt(order.getCreatedAt())
                .updatedAt(order.getUpdatedAt())
                .build();
    }

    public static OrderResponseDto from(Order order, String checkoutUrl, MediaUrlResolver resolver) {
        return from(order, resolver).toBuilder().checkoutUrl(checkoutUrl).build();
    }

    public static OrderResponseDto withReturns(Order order, List<ReturnOrder> returns, MediaUrlResolver resolver) {
        var builder = from(order, resolver).toBuilder()
                .returns(returns.stream().map(ReturnSummaryDto::from).toList());

        // Back-compat: only fill the legacy scalars when there is exactly one return. On a
        // multi-brand order any single address would be wrong for at least one brand — leaving
        // them null forces callers onto `returns` rather than quietly misdirecting a parcel.
        if (returns.size() == 1) {
            ReturnOrder ret = returns.get(0);
            builder.returnNumber(ret.getReturnNumber())
                    .returnReason(ret.getReason() != null ? ret.getReason().name() : null)
                    .returnDescription(ret.getDescription())
                    .returnRequestedAt(ret.getRequestedAt())
                    .returnShipToAddress(ret.getShipToFormatted());
        }
        return builder.build();
    }
}
