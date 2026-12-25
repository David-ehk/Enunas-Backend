package com.enunas.backend.order.dto;

import com.enunas.backend.order.validation.ExactlyOneAddressSource;
import com.enunas.backend.validation.NoHtml;
import com.enunas.backend.payment.CheckoutPaymentMethod;
import com.fasterxml.jackson.annotation.JsonSetter;
import com.fasterxml.jackson.annotation.Nulls;
import jakarta.validation.Valid;
import jakarta.validation.constraints.AssertTrue;
import jakarta.validation.constraints.DecimalMin;
import jakarta.validation.constraints.NotEmpty;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;
import lombok.Data;

import java.math.BigDecimal;
import java.util.List;

@Data
@ExactlyOneAddressSource
public class CreateOrderDto {

    @NotEmpty
    @Valid
    private List<OrderItemRequestDto> items;

    /**
     * A complete inline shipping address. Exactly one of this or {@code savedAddressId} must be
     * set — enforced by {@link ExactlyOneAddressSource}. Validated identically regardless of how
     * the frontend obtained it — this backend does not know or care whether it came from manual
     * entry, an autocomplete widget, or anything else.
     */
    @Valid
    private ShippingAddressDto shippingAddress;

    /** References one of the caller's saved {@code UserAddress} rows. */
    private Long savedAddressId;

    @Size(max = 1000)
    @NoHtml
    private String notes;

    /** Optional single discount code (max one per order — no stacking). */
    @Size(max = 32)
    @Pattern(regexp = "^[A-Za-z0-9_-]*$", message = "must contain only letters, digits, - and _")
    private String discountCode;

    /**
     * Optional post-purchase upsell offer: 10 % off one unit of the offered product's line. Cannot
     * be combined with {@code discountCode}.
     */
    private Long upsellOfferId;

    /**
     * The total the customer saw. The order is refused when it costs something else by now; absent =
     * no check. The preview ignores it.
     */
    @DecimalMin("0")
    private BigDecimal expectedTotal;

    /** Absent or explicit {@code null} = HOSTED (customer picks the method on Mollie's page). */
    @JsonSetter(nulls = Nulls.SKIP)
    private CheckoutPaymentMethod paymentMethod = CheckoutPaymentMethod.HOSTED;

    /** JSON of {@code ApplePayPayment.token}; required for, and only allowed with, APPLE_PAY. */
    @Size(max = 10000)
    private String applePayPaymentToken;

    @AssertTrue(message = "applePayPaymentToken is required for, and only allowed with, APPLE_PAY")
    public boolean isApplePayTokenConsistent() {
        return (applePayPaymentToken != null && !applePayPaymentToken.isBlank())
                == (paymentMethod == CheckoutPaymentMethod.APPLE_PAY);
    }
}
