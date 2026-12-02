package com.enunas.backend.order.integration;

import com.enunas.backend.discount.integration.AbstractDiscountIntegrationTest;
import com.enunas.backend.exception.PaymentException;
import com.enunas.backend.payment.PaymentProvider;
import com.enunas.backend.user.EmailService;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpEntity;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean;

import java.math.BigDecimal;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.doThrow;

/**
 * Chargebacks and refunds made directly in the Mollie dashboard reach us only through the payment
 * webhook, which fires for payments we already recorded as PAID. They must be flagged for an admin.
 * Detection never books anything: who bears a chargeback is a business decision.
 */
@SuppressWarnings({"rawtypes", "unchecked"})
class ExternalReversalDetectionIntegrationTest extends AbstractDiscountIntegrationTest {

    @MockitoBean EmailService emailService;
    @MockitoSpyBean PaymentProvider paymentProvider;

    private String adminToken;
    private String customerToken;

    @Test
    void chargebackOnPaidOrder_isFlaggedOnce_andBooksNothing() {
        long oid = placePaidOrder();
        int ledgerBefore = ledgerCount();
        mockPaymentStore.addChargeback(transactionId(oid), "chb_1", new BigDecimal("119.00"));

        assertThat(webhook(oid).getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(webhook(oid).getStatusCode()).isEqualTo(HttpStatus.OK); // Mollie redelivers

        List<Map> alerts = openAlerts();
        assertThat(alerts).hasSize(1);
        assertThat(alerts.get(0))
                .containsEntry("type", "CHARGEBACK")
                .containsEntry("providerReference", "chb_1");
        assertThat(((Number) alerts.get(0).get("orderId")).longValue()).isEqualTo(oid);
        assertThat(alerts.get(0).get("orderNumber")).isEqualTo(orderRow(oid).get("order_number"));
        assertThat(new BigDecimal(alerts.get(0).get("amount").toString())).isEqualByComparingTo("119.00");
        assertThat(ledgerCount()).isEqualTo(ledgerBefore);
        assertThat(orderRow(oid).get("status")).isEqualTo("PAID");
    }

    @Test
    void refundMadeOutsideTheApp_isFlagged() {
        long oid = placePaidOrder();
        mockPaymentStore.addExternalRefund(transactionId(oid), "re_dashboard", new BigDecimal("10.00"));

        assertThat(webhook(oid).getStatusCode()).isEqualTo(HttpStatus.OK);

        assertThat(openAlerts()).singleElement().satisfies(a -> assertThat((Map<String, Object>) a)
                .containsEntry("type", "EXTERNAL_REFUND")
                .containsEntry("providerReference", "re_dashboard"));
    }

    @Test
    void appsOwnRefund_isNotFlagged() {
        long oid = placePaidOrder();
        ResponseEntity<Map> cancel = rest.exchange("/admin/orders/" + oid + "/cancel", HttpMethod.POST,
                new HttpEntity<>(Map.of("reason", "OTHER"), auth(adminToken)), Map.class);
        assertThat(cancel.getStatusCode().is2xxSuccessful()).as("cancel: %s", cancel.getBody()).isTrue();

        // 200 proves the check ran: a crashing check would leave the list just as empty.
        assertThat(webhook(oid).getStatusCode()).isEqualTo(HttpStatus.OK);

        assertThat(openAlerts()).isEmpty();
    }

    @Test
    void chargebackOnAlreadyRefundedPayment_isStillFlagged() {
        long oid = placePaidOrder();
        ResponseEntity<Map> cancel = rest.exchange("/admin/orders/" + oid + "/cancel", HttpMethod.POST,
                new HttpEntity<>(Map.of("reason", "OTHER"), auth(adminToken)), Map.class);
        assertThat(cancel.getStatusCode().is2xxSuccessful()).as("cancel: %s", cancel.getBody()).isTrue();
        mockPaymentStore.addChargeback(transactionId(oid), "chb_after_refund", new BigDecimal("119.00"));

        assertThat(webhook(oid).getStatusCode()).isEqualTo(HttpStatus.OK);

        assertThat(openAlerts()).singleElement().satisfies(a -> assertThat((Map<String, Object>) a)
                .containsEntry("providerReference", "chb_after_refund"));
    }

    @Test
    void providerFailureWhileChecking_answers500_soMollieRetries() {
        long oid = placePaidOrder();
        mockPaymentStore.addChargeback(transactionId(oid), "chb_2", new BigDecimal("119.00"));
        doThrow(new PaymentException("Mollie unavailable")).when(paymentProvider).listReversals(anyString());

        assertThat(webhook(oid).getStatusCode()).isEqualTo(HttpStatus.INTERNAL_SERVER_ERROR);
    }

    @Test
    void resolvedAlert_leavesTheOpenList_andKeepsWhoAndWhy() {
        long oid = placePaidOrder();
        mockPaymentStore.addChargeback(transactionId(oid), "chb_3", new BigDecimal("119.00"));
        webhook(oid);
        long alertId = ((Number) openAlerts().get(0).get("id")).longValue();

        ResponseEntity<Map> resolved = rest.exchange("/admin/payment-alerts/" + alertId + "/resolve",
                HttpMethod.POST, new HttpEntity<>(Map.of("note", "brand informed"), auth(adminToken)), Map.class);

        assertThat(resolved.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(openAlerts()).isEmpty();
        assertThat(jdbc.queryForMap("SELECT * FROM payment_alerts WHERE id = ?", alertId))
                .containsEntry("resolved_by_admin_email", "admin@it.local")
                .containsEntry("resolution_note", "brand informed");
    }

    @Test
    void customerCannotReadAlerts() {
        placePaidOrder();

        ResponseEntity<String> response = rest.exchange("/admin/payment-alerts", HttpMethod.GET,
                new HttpEntity<>(auth(customerToken)), String.class);

        assertThat(response.getStatusCode()).isEqualTo(HttpStatus.FORBIDDEN);
    }

    // ===== helpers =====

    private long placePaidOrder() {
        seedCustomer();
        seedAdmin();
        BrandFixture a = seedBrand("BrandA", "brand-a", "0.18");
        long listing = seedListing(a.brand(), a.user(), "119.00", 5);
        customerToken = login("customer@it.local", "Customer123!");
        adminToken = login("admin@it.local", "Admin123!");
        long oid = orderId(postOrder(customerToken, null, List.of(item(listing, 1))));
        confirmPaid(oid);
        return oid;
    }

    private String transactionId(long oid) {
        return jdbc.queryForObject("SELECT transaction_id FROM payments WHERE order_id = ?", String.class, oid);
    }

    private ResponseEntity<Void> webhook(long oid) {
        return rest.postForEntity("/webhooks/mollie?id=" + transactionId(oid), null, Void.class);
    }

    private List<Map> openAlerts() {
        ResponseEntity<List> response = rest.exchange("/admin/payment-alerts", HttpMethod.GET,
                new HttpEntity<>(auth(adminToken)), List.class);
        assertThat(response.getStatusCode()).as("alerts: %s", response.getBody()).isEqualTo(HttpStatus.OK);
        return response.getBody();
    }

    private int ledgerCount() {
        return jdbc.queryForObject("SELECT COUNT(*) FROM ledger_entries", Integer.class);
    }
}
