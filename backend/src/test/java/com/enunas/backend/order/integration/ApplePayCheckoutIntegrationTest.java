package com.enunas.backend.order.integration;

import org.junit.jupiter.params.provider.ValueSource;
import org.junit.jupiter.params.ParameterizedTest;
import com.enunas.backend.payment.PaymentRepository;
import com.enunas.backend.exception.PaymentRetryLaterException;
import com.enunas.backend.brandpartner.BrandPartner;
import com.enunas.backend.discount.DiscountService;
import com.enunas.backend.discount.integration.AbstractDiscountIntegrationTest;
import com.enunas.backend.exception.ErrorCode;
import com.enunas.backend.exception.PaymentDeclinedException;
import com.enunas.backend.exception.PaymentException;
import com.enunas.backend.exception.PaymentRejectedException;
import com.enunas.backend.payment.CheckoutPaymentMethod;
import com.enunas.backend.payment.CreatePaymentCommand;
import com.enunas.backend.payment.PaymentProvider;
import com.enunas.backend.payment.PaymentResult;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.springframework.http.HttpEntity;
import org.springframework.http.HttpMethod;
import org.springframework.http.ResponseEntity;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean;

import java.util.HashMap;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

@ExtendWith(OutputCaptureExtension.class)
class ApplePayCheckoutIntegrationTest extends AbstractDiscountIntegrationTest {

    @MockitoBean private PaymentProvider paymentProvider;
    @MockitoSpyBean private DiscountService discountService;
    @MockitoSpyBean private PaymentRepository paymentRepository;

    private static final String TOKEN = "{\"paymentData\":{}}";

    private record Cart(String customerToken, long listingId) {}

    private Cart seedCart() {
        BrandPartner brand = seedBrand("Alpha", "alpha", "0.15").brand();
        seedCustomer();
        long listingId = seedListing(brand, brand.getUser(), "89.95", 5);
        return new Cart(login("customer@it.local", "Customer123!"), listingId);
    }

    @SuppressWarnings("rawtypes")
    private ResponseEntity<Map> postOrder(Cart cart, String discountCode, Map<String, Object> extra) {
        Map<String, Object> body = new HashMap<>();
        body.put("items", List.of(item(cart.listingId(), 1)));
        body.put("shippingAddress", Map.of(
                "firstName", "John", "lastName", "Doe",
                "street", "Hauptstrasse", "houseNumber", "1",
                "city", "Berlin", "postalCode", "10115", "country", "DE"));
        if (discountCode != null) body.put("discountCode", discountCode);
        body.putAll(extra);
        return rest.exchange("/orders", HttpMethod.POST, new HttpEntity<>(body, auth(cart.customerToken())), Map.class);
    }

    private void seedSingleUseDiscount() {
        seedAdmin();
        String adminToken = login("admin@it.local", "Admin123!");
        Map<String, Object> single = new HashMap<>();
        single.put("code", "ONCE");
        single.put("percent", 0.10);
        single.put("maxUses", 1);
        assertThat(createAdminDiscount(adminToken, single).getStatusCode().value()).isEqualTo(201);
    }

    private String paymentMethodOf(long orderId) {
        return jdbc.queryForObject("SELECT payment_method FROM payments WHERE order_id = ?", String.class, orderId);
    }

    @SuppressWarnings("rawtypes")
    @Test
    void applePay_passesMethodAndToken_andReturnsNoCheckoutUrl() {
        Cart cart = seedCart();
        when(paymentProvider.createPayment(any(CreatePaymentCommand.class))).thenReturn(new PaymentResult("tr_ap", null));

        ResponseEntity<Map> resp = postOrder(cart, null, Map.of("paymentMethod", "APPLE_PAY", "applePayPaymentToken", TOKEN));

        assertThat(resp.getStatusCode().value()).isEqualTo(201);
        assertThat(resp.getBody().get("checkoutUrl")).isNull();
        ArgumentCaptor<CreatePaymentCommand> cmd = ArgumentCaptor.forClass(CreatePaymentCommand.class);
        verify(paymentProvider).createPayment(cmd.capture());
        assertThat(cmd.getValue().method()).isEqualTo(CheckoutPaymentMethod.APPLE_PAY);
        assertThat(cmd.getValue().applePayPaymentToken()).isEqualTo(TOKEN);
        long orderId = orderId(resp);
        assertThat(paymentMethodOf(orderId)).isEqualTo("APPLE_PAY");
        assertThat(jdbc.queryForObject("SELECT transaction_id FROM payments WHERE order_id = ?", String.class, orderId))
                .isEqualTo("tr_ap");
    }

    @SuppressWarnings("rawtypes")
    @Test
    void paypal_recordsMethod_andHostedIsDefault() {
        Cart cart = seedCart();
        when(paymentProvider.createPayment(any(CreatePaymentCommand.class))).thenReturn(new PaymentResult("tr_pp", "https://pay.example/x"));

        ResponseEntity<Map> paypal = postOrder(cart, null, Map.of("paymentMethod", "PAYPAL"));
        ResponseEntity<Map> hosted = postOrder(cart, null, Map.of());

        assertThat(paymentMethodOf(orderId(paypal))).isEqualTo("PAYPAL");
        assertThat(paymentMethodOf(orderId(hosted))).isEqualTo("HOSTED");
    }

    @SuppressWarnings("rawtypes")
    @Test
    void applePayDecline_cancelsOrderImmediately_andReleasesDiscount() {
        Cart cart = seedCart();
        seedSingleUseDiscount();
        when(paymentProvider.createPayment(any(CreatePaymentCommand.class)))
                .thenThrow(new PaymentDeclinedException("declined", null));

        ResponseEntity<Map> resp = postOrder(cart, "ONCE", Map.of("paymentMethod", "APPLE_PAY", "applePayPaymentToken", TOKEN));

        assertThat(resp.getStatusCode().value()).isEqualTo(400);
        assertThat(resp.getBody().get("code")).isEqualTo(ErrorCode.PAYMENT_DECLINED.name());
        Map<String, Object> order = jdbc.queryForMap("SELECT status, cancellation_note FROM orders");
        assertThat(order.get("status")).isEqualTo("CANCELLED");
        assertThat(order.get("cancellation_note")).isEqualTo("Apple Pay payment declined.");
        assertThat(jdbc.queryForObject("SELECT status FROM payments", String.class)).isEqualTo("FAILED");
        assertThat(usedCount("ONCE")).isZero();

        when(paymentProvider.createPayment(any(CreatePaymentCommand.class))).thenReturn(new PaymentResult("tr_ok", "https://pay.example/x"));
        assertThat(postOrder(cart, "ONCE", Map.of()).getStatusCode().value()).isEqualTo(201);
    }

    @SuppressWarnings("rawtypes")
    @Test
    void applePayWithoutToken_isRejected_andCreatesNoOrder() {
        Cart cart = seedCart();
        assertThat(postOrder(cart, null, Map.of("paymentMethod", "APPLE_PAY")).getStatusCode().value()).isEqualTo(400);
        assertThat(jdbc.queryForObject("SELECT count(*) FROM orders", Integer.class)).isZero();
    }

    @SuppressWarnings("rawtypes")
    @Test
    void tokenWithoutApplePay_isRejected() {
        Cart cart = seedCart();
        assertThat(postOrder(cart, null, Map.of("paymentMethod", "PAYPAL", "applePayPaymentToken", TOKEN))
                .getStatusCode().value()).isEqualTo(400);
        assertThat(postOrder(cart, null, Map.of("applePayPaymentToken", TOKEN)).getStatusCode().value()).isEqualTo(400);
        assertThat(jdbc.queryForObject("SELECT count(*) FROM orders", Integer.class)).isZero();
    }

    @SuppressWarnings("rawtypes")
    @Test
    void applePayAmbiguousFailure_leavesOrderPending_andLogsMarker(CapturedOutput output) {
        Cart cart = seedCart();
        when(paymentProvider.createPayment(any(CreatePaymentCommand.class))).thenThrow(new PaymentException("timeout"));

        ResponseEntity<Map> resp = postOrder(cart, null, Map.of("paymentMethod", "APPLE_PAY", "applePayPaymentToken", TOKEN));

        assertThat(resp.getStatusCode().value()).isEqualTo(400);
        assertThat(jdbc.queryForObject("SELECT status FROM orders", String.class)).isEqualTo("PENDING");
        assertThat(output).contains("APPLE_PAY_AMBIGUOUS");
    }

    @SuppressWarnings("rawtypes")
    @Test
    void explicitNullMethod_isHosted() {
        Cart cart = seedCart();
        when(paymentProvider.createPayment(any(CreatePaymentCommand.class))).thenReturn(new PaymentResult("tr_h", "https://pay.example/x"));
        Map<String, Object> explicitNull = new HashMap<>();
        explicitNull.put("paymentMethod", null);

        ResponseEntity<Map> resp = postOrder(cart, null, explicitNull);

        assertThat(resp.getStatusCode().value()).isEqualTo(201);
        assertThat(paymentMethodOf(orderId(resp))).isEqualTo("HOSTED");
        ArgumentCaptor<CreatePaymentCommand> cmd = ArgumentCaptor.forClass(CreatePaymentCommand.class);
        verify(paymentProvider).createPayment(cmd.capture());
        assertThat(cmd.getValue().method()).isEqualTo(CheckoutPaymentMethod.HOSTED);
    }

    /** E.g. a wrong Mollie key: our fault, so never "your card was declined", and no provider text leaks. */
    @SuppressWarnings("rawtypes")
    @Test
    void applePayRejectedByConfiguration_leavesOrderPending_andHidesProviderText(CapturedOutput output) {
        Cart cart = seedCart();
        when(paymentProvider.createPayment(any(CreatePaymentCommand.class)))
                .thenThrow(new PaymentRejectedException("Mollie rejected createPayment (HTTP 401): secret detail", null));

        ResponseEntity<Map> resp = postOrder(cart, null, Map.of("paymentMethod", "APPLE_PAY", "applePayPaymentToken", TOKEN));

        assertThat(resp.getStatusCode().value()).isEqualTo(400);
        assertThat(resp.getBody().get("message")).isEqualTo("Could not initiate payment. Please try again.");
        assertThat(resp.getBody().get("code")).isNotEqualTo(ErrorCode.PAYMENT_DECLINED.name());
        assertThat(jdbc.queryForObject("SELECT status FROM orders", String.class)).isEqualTo("PENDING");
        assertThat(output).contains("Payment creation failed").doesNotContain("APPLE_PAY_AMBIGUOUS");
    }

    /** A webhook or admin may change the order while the provider call runs: the decline must not overwrite that. */
    @SuppressWarnings("rawtypes")
    @Test
    void declineLeavesNonPendingOrderAlone() {
        Cart cart = seedCart();
        seedSingleUseDiscount();
        when(paymentProvider.createPayment(any(CreatePaymentCommand.class))).thenAnswer(call -> {
            jdbc.update("UPDATE orders SET status = 'PAID'");
            throw new PaymentDeclinedException("declined", null);
        });

        ResponseEntity<Map> resp = postOrder(cart, "ONCE", Map.of("paymentMethod", "APPLE_PAY", "applePayPaymentToken", TOKEN));

        assertThat(resp.getBody().get("code")).isEqualTo(ErrorCode.PAYMENT_DECLINED.name());
        Map<String, Object> order = jdbc.queryForMap("SELECT status, cancellation_note FROM orders");
        assertThat(order.get("status")).isEqualTo("PAID");
        assertThat(order.get("cancellation_note")).isNull();
        assertThat(jdbc.queryForObject("SELECT status FROM payments", String.class)).isEqualTo("PENDING");
        assertThat(usedCount("ONCE")).isEqualTo(1);
    }

    /** The release is the last step of the cancel, so this also proves the steps before it roll back. */
    @SuppressWarnings("rawtypes")
    @Test
    void declineStillAnswersDeclined_whenTheCancelItselfFails() {
        Cart cart = seedCart();
        seedSingleUseDiscount();
        when(paymentProvider.createPayment(any(CreatePaymentCommand.class)))
                .thenThrow(new PaymentDeclinedException("declined", null));
        doThrow(new IllegalStateException("db down")).when(discountService).releaseUsageOnce(any());

        ResponseEntity<Map> resp = postOrder(cart, "ONCE", Map.of("paymentMethod", "APPLE_PAY", "applePayPaymentToken", TOKEN));

        assertThat(resp.getStatusCode().value()).isEqualTo(400);
        assertThat(resp.getBody().get("code")).isEqualTo(ErrorCode.PAYMENT_DECLINED.name());
        assertThat(jdbc.queryForObject("SELECT status FROM orders", String.class)).isEqualTo("PENDING");
        assertThat(jdbc.queryForObject("SELECT status FROM payments", String.class)).isEqualTo("PENDING");
        assertThat(usedCount("ONCE")).isEqualTo(1);
    }

    private static final String UNCLEAR =
            "We could not confirm your payment. Please check your orders and emails before trying again.";

    @SuppressWarnings("rawtypes")
    @Test
    void applePayTimeout_answersPaymentUnclear() {
        Cart cart = seedCart();
        when(paymentProvider.createPayment(any(CreatePaymentCommand.class))).thenThrow(new PaymentException("timeout"));

        ResponseEntity<Map> resp = postOrder(cart, null, Map.of("paymentMethod", "APPLE_PAY", "applePayPaymentToken", TOKEN));

        assertThat(resp.getStatusCode().value()).isEqualTo(400);
        assertThat(resp.getBody().get("code")).isEqualTo("PAYMENT_UNCLEAR");
        assertThat(resp.getBody().get("message")).isEqualTo(UNCLEAR);
        assertThat(jdbc.queryForObject("SELECT status FROM orders", String.class)).isEqualTo("PENDING");
    }

    @SuppressWarnings("rawtypes")
    @Test
    void applePayIdNotStored_answersPaymentUnclear(CapturedOutput output) {
        Cart cart = seedCart();
        when(paymentProvider.createPayment(any(CreatePaymentCommand.class))).thenReturn(new PaymentResult("tr_a", null));
        doThrow(new IllegalStateException("db down")).when(paymentRepository).attachTransactionId(any(), any());

        ResponseEntity<Map> resp = postOrder(cart, null, Map.of("paymentMethod", "APPLE_PAY", "applePayPaymentToken", TOKEN));

        assertThat(resp.getStatusCode().value()).isEqualTo(400);
        assertThat(resp.getBody().get("code")).isEqualTo("PAYMENT_UNCLEAR");
        assertThat(resp.getBody().get("message")).isEqualTo(UNCLEAR);
        assertThat(output).contains("PAYMENT_LINK_FAILURE");
    }

    /** Mollie answered with a 4xx: nothing was charged, so never "unclear". */
    @SuppressWarnings("rawtypes")
    @ParameterizedTest
    @ValueSource(ints = {401, 429})
    void applePayRefusedByMollie_hasNoCode(int status) {
        Cart cart = seedCart();
        when(paymentProvider.createPayment(any(CreatePaymentCommand.class))).thenThrow(status == 429
                ? new PaymentRetryLaterException("busy", null)
                : new PaymentRejectedException("bad key", null));

        ResponseEntity<Map> resp = postOrder(cart, null, Map.of("paymentMethod", "APPLE_PAY", "applePayPaymentToken", TOKEN));

        assertThat(resp.getBody().get("code")).isNull();
        assertThat(resp.getBody().get("message")).isEqualTo("Could not initiate payment. Please try again.");
    }

    /** Without an inline charge nobody has paid yet. */
    @SuppressWarnings("rawtypes")
    @ParameterizedTest
    @ValueSource(strings = {"HOSTED", "PAYPAL"})
    void redirectMethodTimeout_hasNoCode(String method) {
        Cart cart = seedCart();
        when(paymentProvider.createPayment(any(CreatePaymentCommand.class))).thenThrow(new PaymentException("timeout"));

        ResponseEntity<Map> resp = postOrder(cart, null, Map.of("paymentMethod", method));

        assertThat(resp.getStatusCode().value()).isEqualTo(400);
        assertThat(resp.getBody().get("code")).isNull();
        assertThat(resp.getBody().get("message")).isEqualTo("Could not initiate payment. Please try again.");
    }
}
