package com.enunas.backend.order.integration;

import com.enunas.backend.discount.integration.AbstractDiscountIntegrationTest;
import com.enunas.backend.exception.PaymentException;
import com.enunas.backend.exception.PaymentRejectedException;
import com.enunas.backend.order.OrderExpiryService;
import com.enunas.backend.payment.PaymentProvider;
import com.enunas.backend.payment.RefundCommand;
import com.enunas.backend.payment.RefundResult;
import com.enunas.backend.payment.RefundStatusResult;
import com.enunas.backend.user.EmailService;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.NullSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.HttpEntity;
import org.springframework.http.HttpMethod;
import org.springframework.http.ResponseEntity;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean;

import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.contains;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.doCallRealMethod;
import static org.mockito.Mockito.doReturn;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;

/**
 * A Mollie "paid" that lands on an order which is already CANCELLED — the customer paid at minute
 * 29, the expiry job cancelled at minute 30, the webhook arrived at minute 31. Money was captured,
 * so this must end in a refund, never a silently cancelled paid order. Also covers {@code paidAt}
 * on the order DTO, which is what tells a client "cancelled, nothing charged" apart from
 * "cancelled after payment".
 */
class LatePaymentAutoRefundIntegrationTest extends AbstractDiscountIntegrationTest {

    @Autowired OrderExpiryService orderExpiryService;
    @MockitoBean EmailService emailService;
    @MockitoSpyBean PaymentProvider paymentProvider;

    @Test
    void paymentAfterExpiry_isRefundedAutomatically() {
        long oid = placeExpiredOrder();

        confirmPaid(oid); // the late webhook

        Map<String, Object> order = orderRow(oid);
        assertThat(order.get("status")).isEqualTo("CANCELLED");
        assertThat((String) order.get("cancellation_note")).contains("AUTO_REFUNDED").doesNotContain("REFUND_REQUIRED");

        Map<String, Object> payment = paymentRow(oid);
        assertThat(payment.get("status")).isEqualTo("REFUNDED");
        assertThat(payment.get("paid_at")).isNotNull();

        // The cancelled order books nothing and takes no stock.
        assertThat(ledgerEntries(oid)).isZero();
        assertThat(stock(oid)).isEqualTo(5);

        verify(paymentProvider, times(1)).refundPayment(any(RefundCommand.class));
        verify(emailService).sendPlainTextEmail(eq("customer@it.local"), contains("wird erstattet"), anyString());
    }

    @Test
    void duplicateLateWebhook_refundsOnce() {
        long oid = placeExpiredOrder();

        confirmPaid(oid);
        confirmPaid(oid);

        verify(paymentProvider, times(1)).refundPayment(any(RefundCommand.class));
        verify(emailService, times(1)).sendPlainTextEmail(anyString(), contains("wird erstattet"), anyString());
        assertThat(paymentRow(oid).get("status")).isEqualTo("REFUNDED");
    }

    @Test
    void failedRefund_leavesRefundRequiredFlagForAdmin() {
        long oid = placeExpiredOrder();
        doThrow(new RuntimeException("Mollie unavailable")).when(paymentProvider).refundPayment(any());

        confirmPaid(oid); // must not throw — Mollie would otherwise retry a webhook that no-ops

        assertThat((String) orderRow(oid).get("cancellation_note")).startsWith("REFUND_REQUIRED");
        Map<String, Object> payment = paymentRow(oid);
        assertThat(payment.get("status")).isEqualTo("PAID");
        assertThat(payment.get("paid_at")).isNotNull();
        // The customer is still told their money is coming back.
        verify(emailService).sendPlainTextEmail(eq("customer@it.local"), contains("wird erstattet"), anyString());
    }

    /** ISS-0073: the refund was accepted and fails days later. */
    @Test
    void automaticRefundThatFailsLater_isShownToTheAdminOnce() {
        long oid = placeExpiredOrder();
        confirmPaid(oid);
        String refundId = (String) orderRow(oid).get("refund_transaction_id");
        mockPaymentStore.setRefundStatus(refundId, RefundStatusResult.Status.FAILED);

        webhook(oid);
        webhook(oid); // Mollie redelivers

        assertOneFailedRefundAlert(oid, "ORDER_REFUND_FAILED", refundId);
        assertThat(ledgerEntries(oid)).isZero();
    }

    /** Paid for something that sold out meanwhile, and Mollie does not take the refund: no refund id exists. */
    @Test
    void soldOutPayment_whoseAutomaticRefundFails_isShownToTheAdminOnce() {
        seedCustomer();
        BrandFixture a = seedBrand("BrandA", "brand-a", "0.18");
        long listing = seedListing(a.brand(), a.user(), "119.00", 5);
        long oid = orderId(postOrder(login("customer@it.local", "Customer123!"), null, List.of(item(listing, 1))));
        jdbc.update("UPDATE product_variants SET stock_quantity = 0");
        mockPaymentStore.markPaid((String) paymentRow(oid).get("transaction_id"));
        doThrow(new RuntimeException("Mollie unavailable")).when(paymentProvider).refundPayment(any());

        webhook(oid);
        webhook(oid); // Mollie redelivers

        assertThat(orderRow(oid).get("status")).isEqualTo("CANCELLED");
        assertOneFailedRefundAlert(oid, "REFUND_UNCLEAR", (String) paymentRow(oid).get("transaction_id"));
    }

    /** Mollie took the refund, only its answer was lost: the money is back, so nothing may look failed. */
    @Test
    void lostAnswer_refundIsThere_isRecordedWithoutAnyAlert() {
        long oid = placeExpiredOrder();
        List<String> made = refundWorksButTheAnswerIsLost();

        confirmPaid(oid);
        webhook(oid);

        assertThat(jdbc.queryForList("SELECT * FROM payment_alerts WHERE order_id = ?", oid)).isEmpty();
        Map<String, Object> order = orderRow(oid);
        assertThat(order.get("refund_transaction_id")).isEqualTo(made.get(0));
        assertThat((String) order.get("cancellation_note")).contains("AUTO_REFUNDED").doesNotContain("REFUND_REQUIRED");
        assertThat(paymentRow(oid).get("status")).isEqualTo("REFUNDED");
        verify(paymentProvider, times(1)).refundPayment(any(RefundCommand.class));
    }

    @Test
    void lostAnswer_noRefundOfOursThere_isOneUnclearAlert() {
        long oid = placeExpiredOrder();
        String tx = (String) paymentRow(oid).get("transaction_id");
        doThrow(new PaymentException("read timed out")).when(paymentProvider).refundPayment(any());

        confirmPaid(oid);
        webhook(oid);

        assertOneFailedRefundAlert(oid, "REFUND_UNCLEAR", tx);
        assertThat(alertNote(oid)).isEqualTo(UNCLEAR);
        verify(paymentProvider, times(1)).refundPayment(any(RefundCommand.class));
    }

    /** The refund exists, but Mollie answers the check too late: the later webhook must not add a second alert. */
    @Test
    void lostAnswer_mollieDoesNotAnswerTheCheck_isOneUnclearAlert() {
        long oid = placeExpiredOrder();
        String tx = (String) paymentRow(oid).get("transaction_id");
        refundWorksButTheAnswerIsLost();
        doThrow(new PaymentException("read timed out")).when(paymentProvider).listReversals(anyString());
        mockPaymentStore.markPaid(tx);
        assertThat(rest.postForEntity("/webhooks/mollie?id=" + tx, null, Void.class).getStatusCode().value())
                .isEqualTo(500); // the reversal check got no answer either, Mollie redelivers

        doCallRealMethod().when(paymentProvider).listReversals(anyString());
        webhook(oid);

        assertOneFailedRefundAlert(oid, "REFUND_UNCLEAR", tx);
        assertThat(alertNote(oid)).isEqualTo(UNCLEAR);
        verify(paymentProvider, times(1)).refundPayment(any(RefundCommand.class));
    }

    /** Mollie announces the refund while the app still waits for the answer that never comes. */
    @Test
    void lostAnswer_webhookDuringTheRefund_isNoAlert() {
        long oid = placeExpiredOrder();
        String tx = (String) paymentRow(oid).get("transaction_id");
        doAnswer(call -> {
            call.callRealMethod();
            rest.postForEntity("/webhooks/mollie?id=" + tx, null, Void.class);
            throw new PaymentException("read timed out");
        }).when(paymentProvider).refundPayment(any());

        confirmPaid(oid);
        webhook(oid); // Mollie redelivers

        assertThat(jdbc.queryForList("SELECT * FROM payment_alerts WHERE order_id = ?", oid)).isEmpty();
        assertThat(paymentRow(oid).get("status")).isEqualTo("REFUNDED");
        verify(paymentProvider, times(1)).refundPayment(any(RefundCommand.class));
    }

    /** The server died between Mollie's refund and our record: the claim is still there, so a later webhook records it. */
    @Test
    void refundNeverRecorded_isRecordedByALaterWebhook() {
        long oid = placeExpiredOrder();
        List<String> made = new ArrayList<>();
        doAnswer(call -> {
            made.add(((RefundResult) call.callRealMethod()).refundId());
            throw new Error("server died");
        }).when(paymentProvider).refundPayment(any());
        firstWebhookDies(oid);
        assertThat(webhookStatus(oid)).as("may still be recorded").isEqualTo(500);
        assertThat(paymentRow(oid)).containsEntry("status", "PAID").containsEntry("refund_claim_key",
                "late-refund-" + orderRow(oid).get("order_number"));

        ageClaim(oid);
        webhook(oid);
        webhook(oid);

        assertThat(jdbc.queryForList("SELECT * FROM payment_alerts WHERE order_id = ?", oid)).isEmpty();
        assertThat(paymentRow(oid)).containsEntry("status", "REFUNDED").containsEntry("refund_claim_key", null);
        Map<String, Object> order = orderRow(oid);
        assertThat(order.get("refund_transaction_id")).isEqualTo(made.get(0));
        assertThat((String) order.get("cancellation_note")).contains("AUTO_REFUNDED").doesNotContain("REFUND_REQUIRED");
        verify(paymentProvider, times(1)).refundPayment(any(RefundCommand.class));
    }

    /** ISS-0085: the server died after the payment was stored and before Mollie was asked for the refund. */
    @Test
    void serverDiesBeforeTheRefundCall_repeatedWebhook_isOneUnclearAlert() {
        long oid = placeExpiredOrder();
        doThrow(new Error("server died")).when(paymentProvider).refundPayment(any());
        firstWebhookDies(oid);
        assertThat(webhookStatus(oid)).as("the refund may still be on its way").isEqualTo(500);
        assertThat(jdbc.queryForList("SELECT * FROM payment_alerts WHERE order_id = ?", oid)).isEmpty();

        ageClaim(oid);
        doThrow(new PaymentException("read timed out")).when(paymentProvider).listReversals(anyString());
        assertThat(webhookStatus(oid)).as("Mollie redelivers, the claim waits").isEqualTo(500);
        doCallRealMethod().when(paymentProvider).listReversals(anyString());
        // two repeats at the same moment: one alert, and neither fails on the unique index
        var other = java.util.concurrent.CompletableFuture.supplyAsync(() -> webhookStatus(oid));
        webhook(oid);
        assertThat(other.join()).isEqualTo(200);
        webhook(oid);

        assertOneFailedRefundAlert(oid, "REFUND_UNCLEAR", (String) paymentRow(oid).get("transaction_id"));
        assertThat(alertNote(oid)).isEqualTo(UNCLEAR);
        assertThat(paymentRow(oid)).containsEntry("status", "PAID").containsEntry("refund_claim_key", null);
        verify(paymentProvider, times(1)).refundPayment(any(RefundCommand.class));
    }

    /** Some other refund of the payment is no proof that ours went out. */
    @Test
    void lostAnswer_onlyAForeignRefundThere_staysUnclear() {
        long oid = placeExpiredOrder();
        String tx = (String) paymentRow(oid).get("transaction_id");
        mockPaymentStore.addExternalRefund(tx, "re_other", new BigDecimal("10.00"));
        doThrow(new PaymentException("read timed out")).when(paymentProvider).refundPayment(any());

        confirmPaid(oid);

        assertThat(jdbc.queryForList("SELECT booking_note FROM payment_alerts WHERE order_id = ? "
                + "AND type = 'REFUND_UNCLEAR'", String.class, oid)).containsExactly(UNCLEAR);
        assertThat(paymentRow(oid).get("status")).isEqualTo("PAID");
        assertThat(orderRow(oid).get("refund_transaction_id")).isNull();
    }

    /** An answer without a refund id proves nothing, so it counts like no answer. */
    @ParameterizedTest
    @NullSource
    @ValueSource(strings = " ")
    void answerWithoutRefundId_isOneUnclearAlert(String refundId) {
        long oid = placeExpiredOrder();
        doReturn(new RefundResult(refundId)).when(paymentProvider).refundPayment(any());

        confirmPaid(oid);

        assertOneFailedRefundAlert(oid, "REFUND_UNCLEAR", (String) paymentRow(oid).get("transaction_id"));
        assertThat(alertNote(oid)).isEqualTo(UNCLEAR);
        assertThat(paymentRow(oid).get("status")).isEqualTo("PAID");
    }

    /** Only our own refund waits for its answer, a chargeback of the same payment is shown at once. */
    @Test
    void chargebackWhileTheRefundIsInFlight_isShownWithoutWaiting() {
        long oid = placeExpiredOrder();
        String tx = (String) paymentRow(oid).get("transaction_id");
        List<Map<String, Object>> duringTheRefund = new ArrayList<>();
        doAnswer(call -> {
            Object made = call.callRealMethod();
            mockPaymentStore.addChargeback(tx, "chb_1", new BigDecimal("10.00"));
            assertThat(rest.postForEntity("/webhooks/mollie?id=" + tx, null, Void.class).getStatusCode().value())
                    .isEqualTo(500); // Mollie redelivers for the refund
            duringTheRefund.addAll(jdbc.queryForList("SELECT * FROM payment_alerts WHERE order_id = ?", oid));
            return made;
        }).when(paymentProvider).refundPayment(any());

        confirmPaid(oid);

        assertThat(duringTheRefund).singleElement()
                .satisfies(alert -> assertThat(alert).containsEntry("provider_reference", "chb_1"));
    }

    @Test
    void rejectedRefund_isOneFailedAlertWithoutTheUnclearNote() {
        long oid = placeExpiredOrder();
        doThrow(new PaymentRejectedException("amount too high", null)).when(paymentProvider).refundPayment(any());

        confirmPaid(oid);
        webhook(oid);

        assertOneFailedRefundAlert(oid, "ORDER_REFUND_FAILED", (String) paymentRow(oid).get("transaction_id"));
        assertThat(alertNote(oid)).isNull();
        verify(paymentProvider, times(1)).refundPayment(any(RefundCommand.class));
    }

    @Test
    @SuppressWarnings("rawtypes")
    void paidAt_distinguishesPaidThenCancelledFromNeverPaid() {
        seedCustomer();
        seedAdmin();
        BrandFixture a = seedBrand("BrandA", "brand-a", "0.18");
        long listing = seedListing(a.brand(), a.user(), "119.00", 5);
        String custToken = login("customer@it.local", "Customer123!");
        String adminToken = login("admin@it.local", "Admin123!");

        // Paid, then cancelled by an admin.
        long paidThenCancelled = orderId(postOrder(custToken, null, List.of(item(listing, 1))));
        confirmPaid(paidThenCancelled);
        ResponseEntity<Map> cancel = rest.exchange(
                "/admin/orders/" + paidThenCancelled + "/status?status=CANCELLED", HttpMethod.PATCH,
                new HttpEntity<>(null, auth(adminToken)), Map.class);
        assertThat(cancel.getStatusCode().is2xxSuccessful()).as("cancel: %s", cancel.getBody()).isTrue();
        assertThat(cancel.getBody().get("paidAt")).isNotNull();

        Map customerView = getOrder(custToken, paidThenCancelled);
        assertThat(customerView.get("status")).isEqualTo("CANCELLED");
        assertThat(customerView.get("paidAt")).isNotNull();

        // Never paid, expired.
        long neverPaid = orderId(postOrder(custToken, null, List.of(item(listing, 1))));
        expire(neverPaid);
        Map expiredView = getOrder(custToken, neverPaid);
        assertThat(expiredView.get("status")).isEqualTo("CANCELLED");
        assertThat(expiredView.get("paidAt")).isNull();
    }

    // ===== helpers =====

    private static final String UNCLEAR = "Ergebnis unklar: Mollie hat auf die automatische Erstattung nicht "
            + "geantwortet. Bitte zuerst in Mollie prüfen, ob das Geld schon zurückgegangen ist";

    private String alertNote(long oid) {
        return jdbc.queryForObject("SELECT booking_note FROM payment_alerts WHERE order_id = ?", String.class, oid);
    }

    private List<String> refundWorksButTheAnswerIsLost() {
        List<String> made = new ArrayList<>();
        doAnswer(call -> {
            made.add(((RefundResult) call.callRealMethod()).refundId());
            throw new PaymentException("read timed out");
        }).when(paymentProvider).refundPayment(any());
        return made;
    }

    private void webhook(long oid) {
        assertThat(webhookStatus(oid)).isEqualTo(200);
    }

    private int webhookStatus(long oid) {
        return rest.postForEntity("/webhooks/mollie?id=" + paymentRow(oid).get("transaction_id"), null, Void.class)
                .getStatusCode().value();
    }

    private void firstWebhookDies(long oid) {
        mockPaymentStore.markPaid((String) paymentRow(oid).get("transaction_id"));
        webhookStatus(oid);
    }

    private void ageClaim(long oid) {
        jdbc.update("UPDATE payments SET paid_at = paid_at - interval '11 minutes' WHERE order_id = ?", oid);
    }

    private void assertOneFailedRefundAlert(long oid, String type, String reference) {
        assertThat(jdbc.queryForList("SELECT * FROM payment_alerts WHERE order_id = ?", oid)).singleElement()
                .satisfies(alert -> {
                    assertThat(alert).containsEntry("type", type)
                            .containsEntry("provider_reference", reference).containsEntry("resolved_at", null);
                    assertThat((java.math.BigDecimal) alert.get("amount")).isEqualByComparingTo("123.99");
                });
    }

    private long placeExpiredOrder() {
        seedCustomer();
        BrandFixture a = seedBrand("BrandA", "brand-a", "0.18");
        long listing = seedListing(a.brand(), a.user(), "119.00", 5);
        String custToken = login("customer@it.local", "Customer123!");
        long oid = orderId(postOrder(custToken, null, List.of(item(listing, 1))));
        expire(oid);
        assertThat(orderRow(oid).get("status")).isEqualTo("CANCELLED");
        return oid;
    }

    /** Backdates the order past the hold window and runs the real expiry job. */
    private void expire(long oid) {
        jdbc.update("UPDATE orders SET created_at = ? WHERE id = ?", LocalDateTime.now().minusMinutes(31), oid);
        // Mollie ended the payment too: since 2026-12-24 an order whose payment is still open there is kept.
        mockPaymentStore.setProviderState((String) paymentRow(oid).get("transaction_id"), "expired", null);
        orderExpiryService.cancelExpiredPendingOrders();
    }

    @SuppressWarnings("rawtypes")
    private Map getOrder(String token, long oid) {
        ResponseEntity<Map> resp = rest.exchange("/orders/" + oid, HttpMethod.GET,
                new HttpEntity<>(null, auth(token)), Map.class);
        assertThat(resp.getStatusCode().is2xxSuccessful()).as("get order: %s", resp.getBody()).isTrue();
        return resp.getBody();
    }

    private Map<String, Object> paymentRow(long oid) {
        return jdbc.queryForMap("SELECT * FROM payments WHERE order_id = ?", oid);
    }

    private int ledgerEntries(long oid) {
        return jdbc.queryForObject("SELECT COUNT(*) FROM ledger_entries WHERE order_id = ?", Integer.class, oid);
    }

    private int stock(long oid) {
        return jdbc.queryForObject(
                "SELECT pv.stock_quantity FROM product_variants pv JOIN order_items oi ON oi.variant_id = pv.id"
                        + " WHERE oi.order_id = ?", Integer.class, oid);
    }
}
