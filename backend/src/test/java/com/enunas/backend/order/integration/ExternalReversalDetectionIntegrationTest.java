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
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;

/**
 * Chargebacks and refunds made directly in the Mollie dashboard reach us only through the payment
 * webhook, which fires for payments we already recorded as PAID. They must be flagged for an admin.
 * A new chargeback is booked against the brand once; external refunds stay flag-only.
 */
@SuppressWarnings({"rawtypes", "unchecked"})
class ExternalReversalDetectionIntegrationTest extends AbstractDiscountIntegrationTest {

    @MockitoBean EmailService emailService;
    @MockitoSpyBean PaymentProvider paymentProvider;

    private String adminToken;
    private String customerToken;

    @Test
    void chargebackOnPaidOrder_isFlaggedOnce_andBookedOnceAgainstBrand() {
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
        assertThat(alerts.get(0)).containsEntry("bookingStatus", "BOOKED");
        List<Map<String, Object>> chbRows = jdbc.queryForList(
                "SELECT entry_type, total_amount FROM ledger_entries WHERE external_reference_id IN ('chb_1','chb_1:SHIPPING')");
        assertThat(chbRows).isNotEmpty().allSatisfy(r -> assertThat(r.get("entry_type")).isEqualTo("REFUND_REVERSAL"));
        BigDecimal booked = chbRows.stream().map(r -> (BigDecimal) r.get("total_amount"))
                .reduce(BigDecimal.ZERO, BigDecimal::add);
        // the chargeback (119.00) is below the order total, so exactly its amount is booked
        assertThat(booked).isEqualByComparingTo("-119.00");
        assertThat(ledgerCount()).isEqualTo(ledgerBefore + chbRows.size());
        assertThat(orderRow(oid).get("status")).isEqualTo("PAID");
    }

    private static final String DEBT_MAIL_SUBJECT = "Enunas: Chargeback \u2013 Brand-Guthaben negativ";

    @Test
    void chargebackAfterPayout_leavesDebt_andMailsAdminOnce() {
        long oid = placePaidOrder();
        releaseAllPending(oid);
        long brandId = jdbc.queryForObject("SELECT id FROM brand_partners LIMIT 1", Long.class);
        brandPayoutProfileRepository.save(com.enunas.backend.brandpartner.brandpayoutprofile.BrandPayoutProfile.builder()
                .brandPartner(brandPartnerRepository.findById(brandId).orElseThrow())
                .iban("DE89370400440532013000").bankAccountHolder("BrandA GmbH").build());
        generateApproveAndPayPayout(adminToken, brandId, "QONTO-CHB-1");
        mockPaymentStore.addChargeback(transactionId(oid), "chb_debt", new BigDecimal("119.00"));

        assertThat(webhook(oid).getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(webhook(oid).getStatusCode()).isEqualTo(HttpStatus.OK); // Mollie redelivers

        Map<String, Object> eco = jdbc.queryForMap(
                "SELECT outstanding_debt, payout_balance FROM brand_economics WHERE brand_id = ?", brandId);
        assertThat((BigDecimal) eco.get("outstanding_debt")).isGreaterThan(BigDecimal.ZERO);
        assertThat((BigDecimal) eco.get("payout_balance")).isEqualByComparingTo("0");
        verify(emailService, times(1)).sendPlainTextEmail(anyString(), eq(DEBT_MAIL_SUBJECT), anyString());
    }

    @Test
    void chargebackCoveredByTheHold_sendsNoDebtMail() {
        long oid = placePaidOrder();
        mockPaymentStore.addChargeback(transactionId(oid), "chb_hold", new BigDecimal("119.00"));

        assertThat(webhook(oid).getStatusCode()).isEqualTo(HttpStatus.OK);

        assertThat(jdbc.queryForObject("SELECT outstanding_debt FROM brand_economics LIMIT 1", BigDecimal.class))
                .isEqualByComparingTo("0");
        verify(emailService, never()).sendPlainTextEmail(anyString(), eq(DEBT_MAIL_SUBJECT), anyString());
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

    /** ISS-0073: Mollie accepts the refund of a whole order and lets it fail days later. */
    @Test
    void wholeOrderRefundThatFailsLater_isFlaggedOnce() {
        long oid = placePaidOrder();
        assertThat(rest.exchange("/admin/orders/" + oid + "/cancel", HttpMethod.POST,
                new HttpEntity<>(Map.of("reason", "OTHER"), auth(adminToken)), Map.class)
                .getStatusCode()).isEqualTo(HttpStatus.OK);
        String refundId = (String) orderRow(oid).get("refund_transaction_id");
        int ledgerBefore = ledgerCount();
        mockPaymentStore.setRefundStatus(refundId, com.enunas.backend.payment.RefundStatusResult.Status.FAILED);

        assertThat(webhook(oid).getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(webhook(oid).getStatusCode()).isEqualTo(HttpStatus.OK); // Mollie redelivers

        assertThat(openAlerts()).singleElement().satisfies(a -> {
            assertThat((Map<String, Object>) a).containsEntry("type", "ITEM_REFUND_FAILED")
                    .containsEntry("providerReference", refundId);
            assertThat(new BigDecimal(a.get("amount").toString())).isEqualByComparingTo("123.99");
        });
        assertThat(orderRow(oid).get("status")).isEqualTo("CANCELLED");
        assertThat(ledgerCount()).isEqualTo(ledgerBefore);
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
