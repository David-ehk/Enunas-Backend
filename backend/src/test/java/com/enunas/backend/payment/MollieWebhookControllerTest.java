package com.enunas.backend.payment;

import com.enunas.backend.order.ReturnRefundService;
import jakarta.persistence.EntityManager;
import java.time.LocalDateTime;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.never;
import com.enunas.backend.discount.integration.AbstractDiscountIntegrationTest;
import com.enunas.backend.exception.PaymentException;
import com.enunas.backend.brandpartner.BrandPartner;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.springframework.http.HttpEntity;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpMethod;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.util.LinkedMultiValueMap;

import java.math.BigDecimal;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/** ISS-0059: a charge whose Mollie answer got lost is linked to its order by the webhook. */
@ExtendWith(OutputCaptureExtension.class)
class MollieWebhookControllerTest extends AbstractDiscountIntegrationTest {

    @MockitoBean private PaymentProvider paymentProvider;
    @MockitoSpyBean private ReturnRefundService returnRefundService;
    @Autowired private PaymentRepository paymentRepository;
    @Autowired private EntityManager entityManager;

    private String customerToken;
    private long listingId;

    @BeforeEach
    void cart() {
        BrandPartner brand = seedBrand("Alpha", "alpha", "0.15").brand();
        seedCustomer();
        listingId = seedListing(brand, brand.getUser(), "89.95", 5);
        customerToken = login("customer@it.local", "Customer123!");
    }

    @SuppressWarnings("rawtypes")
    private ResponseEntity<Map> postApplePayOrder() {
        Map<String, Object> body = Map.of(
                "items", List.of(item(listingId, 1)),
                "shippingAddress", Map.of(
                        "firstName", "John", "lastName", "Doe",
                        "street", "Hauptstrasse", "houseNumber", "1",
                        "city", "Berlin", "postalCode", "10115", "country", "DE"),
                "paymentMethod", "APPLE_PAY",
                "applePayPaymentToken", "{\"paymentData\":{}}");
        return rest.exchange("/orders", HttpMethod.POST, new HttpEntity<>(body, auth(customerToken)), Map.class);
    }

    /** An order whose payment row has no id, because Mollie's answer got lost. */
    private void loseApplePayAnswer() {
        when(paymentProvider.createPayment(any(CreatePaymentCommand.class))).thenThrow(new PaymentException("timeout"));
        assertThat(postApplePayOrder().getStatusCode().value()).isEqualTo(400);
    }

    @SuppressWarnings("rawtypes")
    private ResponseEntity<Map> webhook(String id) {
        var h = new HttpHeaders();
        h.setContentType(MediaType.APPLICATION_FORM_URLENCODED);
        var form = new LinkedMultiValueMap<String, String>();
        form.add("id", id);
        return rest.exchange("/webhooks/mollie", HttpMethod.POST, new HttpEntity<>(form, h), Map.class);
    }

    private int status(String id) {
        return webhook(id).getStatusCode().value();
    }

    private BigDecimal total() {
        return jdbc.queryForObject("SELECT total FROM orders", BigDecimal.class);
    }

    private String orderNumber() {
        return jdbc.queryForObject("SELECT order_number FROM orders", String.class);
    }

    private void mollieHas(String id, boolean paid, BigDecimal amount, String orderNumber) {
        when(paymentProvider.getPaymentDetails(id)).thenReturn(new PaymentDetails(paid, amount, orderNumber));
    }

    private String orderStatus() {
        return jdbc.queryForObject("SELECT status FROM orders", String.class);
    }

    private String transactionId() {
        return jdbc.queryForObject("SELECT transaction_id FROM payments", String.class);
    }

    private int ledgerRows() {
        return jdbc.queryForObject("SELECT count(*) FROM ledger_entries", Integer.class);
    }

    /** Apple Pay can be paid before the id is attached: 404 makes Mollie retry instead of dropping it. */
    @Test
    void webhookForUnknownPaymentIdAnswers404SoMollieRetries() {
        when(paymentProvider.getPaymentDetails("tr_unknown")).thenThrow(new PaymentException("not found"));
        assertThat(status("tr_unknown")).isEqualTo(404);
    }

    /** The ordinary path: the first paid webhook must answer 200, not 500 after having confirmed. */
    @Test
    void storedPaymentId_paid_answers200() {
        loseApplePayAnswer();
        jdbc.update("UPDATE payments SET transaction_id = 'tr_1'");
        mollieHas("tr_1", true, total(), null);

        assertThat(status("tr_1")).isEqualTo(200);
        assertThat(orderStatus()).isEqualTo("PAID");
    }

    @Test
    void lostApplePayCharge_isLinkedAndPaid() {
        loseApplePayAnswer();
        mollieHas("tr_1", true, total(), orderNumber());

        assertThat(status("tr_1")).isEqualTo(200);

        assertThat(orderStatus()).isEqualTo("PAID");
        assertThat(transactionId()).isEqualTo("tr_1");
        verify(paymentProvider, times(1)).getPaymentDetails("tr_1");
    }

    @Test
    void lostChargeOnExpiredOrder_isRefundedAutomatically() {
        loseApplePayAnswer();
        jdbc.update("UPDATE orders SET status = 'CANCELLED'");
        mollieHas("tr_1", true, total(), orderNumber());
        when(paymentProvider.refundPayment(any())).thenReturn(new RefundResult("re_1"));

        assertThat(status("tr_1")).isEqualTo(200);

        var refund = org.mockito.ArgumentCaptor.forClass(RefundCommand.class);
        verify(paymentProvider, times(1)).refundPayment(refund.capture());
        assertThat(refund.getValue().paymentId()).isEqualTo("tr_1");
        assertThat(jdbc.queryForObject("SELECT status FROM payments", String.class)).isEqualTo("REFUNDED");
        assertThat(orderStatus()).isEqualTo("CANCELLED");
    }

    @Test
    void repeatedWebhook_confirmsOnce() {
        loseApplePayAnswer();
        mollieHas("tr_1", true, total(), orderNumber());

        assertThat(status("tr_1")).isEqualTo(200);
        int rows = ledgerRows();
        assertThat(rows).isPositive();
        assertThat(status("tr_1")).isEqualTo(200);

        assertThat(ledgerRows()).isEqualTo(rows);
    }

    @Test
    void unknownPayment_notPaid_storesNothing() {
        loseApplePayAnswer();
        mollieHas("tr_1", false, total(), orderNumber());

        assertThat(status("tr_1")).isEqualTo(200);

        assertThat(transactionId()).isNull();
        assertThat(orderStatus()).isEqualTo("PENDING");
    }

    @Test
    void unknownPayment_wrongAmount_storesNothing(CapturedOutput output) {
        loseApplePayAnswer();
        mollieHas("tr_1", true, total().add(BigDecimal.ONE), orderNumber());

        assertThat(status("tr_1")).isEqualTo(400);

        assertThat(transactionId()).isNull();
        assertThat(orderStatus()).isEqualTo("PENDING");
        assertThat(output).contains("AMOUNT MISMATCH");
    }

    @Test
    void secondPaidPayment_neverReplacesTheFirst(CapturedOutput output) {
        loseApplePayAnswer();
        jdbc.update("UPDATE payments SET transaction_id = 'tr_1'");
        mollieHas("tr_2", true, total(), orderNumber());

        assertThat(status("tr_2")).isEqualTo(200);

        assertThat(transactionId()).isEqualTo("tr_1");
        assertThat(orderStatus()).isEqualTo("PENDING");
        assertThat(output).contains("UNLINKED_PAYMENT");
    }

    @Test
    void unknownPayment_unknownOrderNumber_answers404() {
        mollieHas("tr_1", true, BigDecimal.TEN, "ENS-NOPE");
        assertThat(status("tr_1")).isEqualTo(404);
    }

    @SuppressWarnings("rawtypes")
    @Test
    void webhookBeforeCheckoutStoresTheId_stillAnswers201(CapturedOutput output) {
        when(paymentProvider.createPayment(any(CreatePaymentCommand.class))).thenAnswer(call -> {
            mollieHas("tr_ap", true, total(), orderNumber());
            assertThat(status("tr_ap")).isEqualTo(200);
            return new PaymentResult("tr_ap", null);
        });

        ResponseEntity<Map> resp = postApplePayOrder();

        assertThat(resp.getStatusCode().value()).isEqualTo(201);
        assertThat(orderStatus()).isEqualTo("PAID");
        assertThat(transactionId()).isEqualTo("tr_ap");
        assertThat(output).doesNotContain("PAYMENT_LINK_FAILURE");
    }

    /** The id is public input: anything that can't be a Mollie id costs no lookup. */
    @ParameterizedTest
    @ValueSource(strings = {"abc", "tr_", "tr_a/b", "tr_a?x=1", "re_1"})
    void malformedUnknownId_answers404_withoutAskingMollie(String id) {
        assertThat(status(id)).isEqualTo(404);
        verify(paymentProvider, never()).getPaymentDetails(any());
    }

    @Test
    void sessionClearedDuringRefundStatus_stillConfirms() {
        loseApplePayAnswer();
        jdbc.update("UPDATE payments SET transaction_id = 'tr_1'");
        mollieHas("tr_1", true, total(), orderNumber());
        doAnswer(call -> {
            entityManager.clear();
            return null;
        }).when(returnRefundService).onProviderRefundStatus("tr_1");

        webhook("tr_1");

        assertThat(orderStatus()).isEqualTo("PAID");
    }

    @Test
    void linkingTheId_touchesUpdatedAt() {
        loseApplePayAnswer();
        jdbc.update("UPDATE payments SET updated_at = TIMESTAMP '2000-01-01 00:00:00'");

        paymentRepository.attachTransactionId(jdbc.queryForObject("SELECT id FROM payments", Long.class), "tr_1");

        assertThat(jdbc.queryForObject("SELECT updated_at FROM payments", LocalDateTime.class))
                .isAfter(LocalDateTime.now().minusMinutes(1));
    }

    /** Declined at checkout (order cancelled, row FAILED), but Mollie reports it paid after all. */
    @Test
    void paidAfterDecline_isRefundedOnce() {
        loseApplePayAnswer();
        jdbc.update("UPDATE orders SET status = 'CANCELLED'");
        jdbc.update("UPDATE payments SET status = 'FAILED'");
        mollieHas("tr_1", true, total(), orderNumber());
        when(paymentProvider.refundPayment(any())).thenReturn(new RefundResult("re_1"));

        webhook("tr_1");
        webhook("tr_1");

        verify(paymentProvider, times(1)).refundPayment(any());
    }
}
