package com.enunas.backend.order.integration;

import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.beans.factory.annotation.Autowired;
import com.enunas.backend.order.OrderLock;
import com.enunas.backend.exception.PaymentException;
import com.enunas.backend.exception.PaymentRetryLaterException;
import com.enunas.backend.payment.RefundCommand;
import com.enunas.backend.payment.RefundStatusResult;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.http.HttpEntity;
import org.springframework.http.HttpMethod;
import org.springframework.http.ResponseEntity;

import java.math.BigDecimal;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.atLeast;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.doCallRealMethod;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;

/**
 * Money that already went back in Mollie's own dashboard is never sent a second time. "Sent" means a
 * call of {@code refundPayment}. Returns: brand A and B each sold 2 units of 50.00, one of each goes back.
 */
@SuppressWarnings("rawtypes")
class RefundGuardIntegrationTest extends AbstractReturnRefundIntegrationTest {

    private static final String UNCLEAR = "Für diese Bestellung ist schon Geld zurückgegangen, das noch nicht geklärt "
            + "ist. Es wurde nichts erstattet. Bitte zuerst unter „Zahlungswarnungen“ klären";
    private static final String NO_ANSWER = "Mollie konnte nicht geprüft werden. Es wurde nichts geändert und nichts "
            + "erstattet. Bitte in einigen Minuten erneut versuchen";
    private static final String OVER_PAYMENT = "Es wurde nichts erstattet: Zusammen mit Rückbuchungen und früheren "
            + "Erstattungen wäre es mehr, als der Kunde bezahlt hat. Ist das Paket noch nicht versendet, soll die "
            + "Marke es stoppen";
    private static final String WHOLE_ORDER_REFUNDED = "Es wurde nichts erstattet: Die ganze Bestellung ist schon "
            + "erstattet. Ist ein Paket noch nicht versendet, soll die Marke es stoppen";

    @Test
    void dashboardRefund_webhookNotHereYet_nothingIsSent() {
        ReturnFixture f = twoBrandsDelivered();
        String a = receivedReturn(f, f.a1(), 1);
        mockPaymentStore.addExternalRefund(transactionIdOf(f.orderId()), "re_1", new BigDecimal("50.00"));

        assertRefused(releaseRefund(f.adminToken(), a, null), UNCLEAR);

        assertSent(0);
        assertThat(returnRow(a).get("refund_claim_key")).isNull();
        assertThat(alerts(f.orderId())).singleElement().satisfies(alert -> {
            assertThat(alert).containsEntry("type", "EXTERNAL_REFUND").containsEntry("resolved_at", null);
            assertThat((BigDecimal) alert.get("amount")).isEqualByComparingTo("50.00");
        });
    }

    @ParameterizedTest
    @ValueSource(strings = {"goodwill", "chargeback"})
    void unclearMoney_blocksUntilTheAlertIsClosed(String kind) {
        ReturnFixture f = twoBrandsDelivered();
        String a = receivedReturn(f, f.a1(), 1);
        String tx = transactionIdOf(f.orderId());
        if (kind.equals("goodwill")) mockPaymentStore.addExternalRefund(tx, "re_1", new BigDecimal("20.00"));
        else mockPaymentStore.addChargeback(tx, "chb_1", new BigDecimal("50.00"));
        assertRefused(releaseRefund(f.adminToken(), a, null), UNCLEAR);
        assertSent(0);

        long alertId = ((Number) alerts(f.orderId()).get(0).get("id")).longValue();
        assertThat(rest.exchange("/admin/payment-alerts/" + alertId + "/resolve", HttpMethod.POST,
                new HttpEntity<>(Map.of("note", "Kulanz"), auth(f.adminToken())), Map.class)
                .getStatusCode().value()).isEqualTo(200);

        assertThat(releaseRefund(f.adminToken(), a, null).getStatusCode().value()).isEqualTo(200);
        assertThat(assertSent(1).get(0).amount()).isEqualByComparingTo("50.00");
    }

    @Test
    void mollieDoesNotAnswer_noReturnRefundIsSent() {
        ReturnFixture f = twoBrandsDelivered();
        String a = receivedReturn(f, f.a1(), 1);

        doThrow(new PaymentException("read timed out")).when(paymentProvider).listReversals(anyString());
        assertRefused(releaseRefund(f.adminToken(), a, null), NO_ANSWER);
        doThrow(new PaymentRetryLaterException("429", null)).when(paymentProvider).listReversals(anyString());
        assertThat(releaseRefund(f.adminToken(), a, null).getStatusCode().value()).isEqualTo(503);

        assertSent(0);
        assertThat(returnRow(a).get("refund_claim_key")).isNull();
    }

    @Test
    void mollieDoesNotAnswer_noItemIsCancelled() {
        Fixture f = paidTwoBrandOrder(null);

        doThrow(new PaymentException("read timed out")).when(paymentProvider).listReversals(anyString());
        assertRefused(cancelItems(f.adminToken(), f.orderId(), List.of(f.a1())), NO_ANSWER);
        doThrow(new PaymentRetryLaterException("429", null)).when(paymentProvider).listReversals(anyString());
        assertThat(cancelItems(f.adminToken(), f.orderId(), List.of(f.a1())).getStatusCode().value()).isEqualTo(503);

        assertSent(0);
        assertThat(claimKeyOf(f.a1())).isNull();
    }

    @Test
    void itemCancel_isGuardedToo() {
        Fixture f = paidTwoBrandOrder(null);
        mockPaymentStore.addExternalRefund(transactionIdOf(f.orderId()), "re_1", new BigDecimal("50.00"));

        assertRefused(cancelItems(f.adminToken(), f.orderId(), List.of(f.a1())), UNCLEAR);

        assertSent(0);
        assertThat(itemRow(f.a1()).get("cancelled_at")).isNull();
    }

    @Test
    void wholeOrderCancel_withOpenAlert_is409() {
        Fixture f = paidTwoBrandOrder(null);
        mockPaymentStore.addExternalRefund(transactionIdOf(f.orderId()), "re_1", new BigDecimal("50.00"));
        webhook(f.orderId());

        assertRefused(rest.exchange("/admin/orders/" + f.orderId() + "/cancel", HttpMethod.POST,
                new HttpEntity<>(Map.of("reason", "OTHER"), auth(f.adminToken())), Map.class), UNCLEAR);

        assertSent(0);
        assertThat(orderStatus(f.orderId())).isEqualTo("PAID");
    }

    @Test
    void alertArrivesAfterTheQuestion_isSeenUnderTheLock_return() {
        ReturnFixture f = twoBrandsDelivered();
        String a = receivedReturn(f, f.a1(), 1);
        alertArrivesAfterTheQuestion(f.orderId());

        assertRefused(releaseRefund(f.adminToken(), a, null), UNCLEAR);

        assertSent(0);
        assertThat(returnRow(a).get("refund_claim_key")).isNull();
    }

    @Test
    void alertArrivesAfterTheQuestion_isSeenUnderTheLock_itemCancel() {
        Fixture f = paidTwoBrandOrder(null);
        alertArrivesAfterTheQuestion(f.orderId());

        assertRefused(cancelItems(f.adminToken(), f.orderId(), List.of(f.a1())), UNCLEAR);

        assertSent(0);
        assertThat(claimKeyOf(f.a1())).isNull();
    }

    @Test
    void wrongReleaseOfAReturn_isRefused() {
        ReturnFixture f = twoBrandsDelivered();
        String a = receivedReturn(f, f.a1(), 1);
        List<String> made = refundWorksButTheAnswerIsLost();
        assertThat(releaseRefund(f.adminToken(), a, null).getStatusCode().value()).isEqualTo(409);
        jdbc.update("UPDATE returns SET refund_claimed_at = now() - interval '10 minutes' WHERE return_number = ?", a);

        doThrow(new PaymentException("read timed out")).when(paymentProvider).listReversals(anyString());
        assertRefused(reconcileReturn(f, a, "RELEASE", null), NO_ANSWER);
        doCallRealMethod().when(paymentProvider).listReversals(anyString());
        assertRefused(reconcileReturn(f, a, "RELEASE", null), alreadyRefunded(made.get(0)));
        assertThat(returnRow(a).get("refund_claim_key")).isNotNull();

        assertThat(reconcileReturn(f, a, "RECORD", made.get(0)).getStatusCode().value()).isEqualTo(200);
        assertThat(reversals(f.orderId())).singleElement()
                .satisfies(r -> assertThat((BigDecimal) r.get("total_amount")).isEqualByComparingTo("-50.00"));
        assertSent(1);
    }

    @Test
    void wrongReleaseOfAnItemCancel_isRefused() {
        Fixture f = paidTwoBrandOrder(null);
        List<String> made = refundWorksButTheAnswerIsLost();
        assertThat(cancelItems(f.adminToken(), f.orderId(), List.of(f.a1())).getStatusCode().value()).isEqualTo(409);
        jdbc.update("UPDATE order_items SET cancelled_at = now() - interval '10 minutes' WHERE id = ?", f.a1());
        String key = claimKeyOf(f.a1());

        doThrow(new PaymentException("read timed out")).when(paymentProvider).listReversals(anyString());
        assertRefused(reconcile(f.adminToken(), f.orderId(), key, "RELEASE", null), NO_ANSWER);
        doCallRealMethod().when(paymentProvider).listReversals(anyString());
        assertRefused(reconcile(f.adminToken(), f.orderId(), key, "RELEASE", null), alreadyRefunded(made.get(0)));
        assertThat(claimKeyOf(f.a1())).isEqualTo(key);

        assertThat(reconcile(f.adminToken(), f.orderId(), key, "RECORD", made.get(0)).getStatusCode().value())
                .isEqualTo(200);
        assertThat(reversals(f.orderId())).singleElement()
                .satisfies(r -> assertThat((BigDecimal) r.get("total_amount")).isEqualByComparingTo("-119.00"));
        assertSent(1);
    }

    @Test
    void ownRefundInFlight_isNoAlert_return() {
        ReturnFixture f = twoBrandsDelivered();
        String a = receivedReturn(f, f.a1(), 1);
        webhookArrivesDuringTheRefund(f.orderId());

        assertThat(releaseRefund(f.adminToken(), a, null).getStatusCode().value()).isEqualTo(200);

        assertThat(alerts(f.orderId())).isEmpty();
    }

    @Test
    void ownRefundInFlight_isNoAlert_itemCancel() {
        Fixture f = paidTwoBrandOrder(null);
        webhookArrivesDuringTheRefund(f.orderId());

        assertThat(cancelItems(f.adminToken(), f.orderId(), List.of(f.a1())).getStatusCode().value()).isEqualTo(200);

        assertThat(alerts(f.orderId())).isEmpty();
    }

    /** The key only excuses a refund that is still in flight: a second one for a finished claim is money sent twice. */
    @Test
    void secondRefundOfAFinishedClaim_isUnclearMoney() {
        ReturnFixture f = twoBrandsDelivered();
        String a = receivedReturn(f, f.a1(), 1);
        assertThat(releaseRefund(f.adminToken(), a, null).getStatusCode().value()).isEqualTo(200);
        String second = paymentProvider.refundPayment(new RefundCommand(transactionIdOf(f.orderId()),
                new BigDecimal("50.00"), "r", "other", Map.of("claimKey", returnRow(a).get("refund_claim_key")))).refundId();

        webhook(f.orderId());

        assertThat(alerts(f.orderId())).singleElement()
                .satisfies(alert -> assertThat(alert).containsEntry("provider_reference", second));
    }

    // ===== never more than the customer paid =====

    @Test
    void fullChargeback_alertClosed_noCancelIsSent() {
        Fixture f = paidTwoBrandOrder(null);
        closedChargeback(f.orderId(), f.adminToken(), paid(f.orderId()));

        assertRefused(cancelWholeOrder(f), OVER_PAYMENT);
        assertRefused(cancelItems(f.adminToken(), f.orderId(), List.of(f.a1())), OVER_PAYMENT);

        assertSent(0);
        assertThat(claimKeyOf(f.a1())).isNull();
        assertThat(orderStatus(f.orderId())).isEqualTo("PAID");
    }

    /** Both reasons apply; the open alert is the one the admin can act on. */
    @Test
    void fullChargeback_alertOpen_adminReadsToClearTheAlert() {
        Fixture f = paidTwoBrandOrder(null);
        mockPaymentStore.addChargeback(transactionIdOf(f.orderId()), "chb_1", paid(f.orderId()));
        webhook(f.orderId());

        assertRefused(cancelWholeOrder(f), UNCLEAR);
        assertRefused(cancelItems(f.adminToken(), f.orderId(), List.of(f.a1())), UNCLEAR);

        assertSent(0);
    }

    @Test
    void fullChargeback_alertClosed_noReturnRefundIsSent() {
        ReturnFixture f = twoBrandsDelivered();
        String a = receivedReturn(f, f.a1(), 1);
        closedChargeback(f.orderId(), f.adminToken(), paid(f.orderId()));

        assertRefused(releaseRefund(f.adminToken(), a, null), OVER_PAYMENT);

        assertSent(0);
        assertThat(returnRow(a).get("refund_claim_key")).isNull();
    }

    /** A resend is a new refund at Mollie, so it is checked like the first one. */
    @Test
    void fullChargeback_alertClosed_noFailedRefundIsSentAgain() {
        ReturnFixture f = twoBrandsDelivered();
        String a = receivedReturn(f, f.a1(), 1);
        mockPaymentStore.forceNextRefundStatus(RefundStatusResult.Status.FAILED);
        assertThat(releaseRefund(f.adminToken(), a, null).getStatusCode().value()).isEqualTo(200);
        assertThat(returnRow(a).get("refund_state")).isEqualTo("FAILED");
        closedChargeback(f.orderId(), f.adminToken(), paid(f.orderId()));

        assertRefused(releaseRefund(f.adminToken(), a, null), OVER_PAYMENT);

        assertSent(1);
        assertThat(returnRow(a).get("refund_state")).isEqualTo("FAILED");
    }

    @Test
    void smallChargeback_leavesRoomForAReturn() {
        ReturnFixture f = twoBrandsDelivered();
        String a = receivedReturn(f, f.a1(), 1);
        closedChargeback(f.orderId(), f.adminToken(), new BigDecimal("20.00"));

        assertThat(releaseRefund(f.adminToken(), a, null).getStatusCode().value()).isEqualTo(200);

        assertThat(assertSent(1).get(0).amount()).isEqualByComparingTo("50.00");
    }

    /** The first return of 50.00 fills the payment to the cent, the second one has no room left. */
    @Test
    void refundUpToExactlyThePayment_isSent_theNextOneIsNot() {
        ReturnFixture f = twoBrandsDelivered();
        String a = receivedReturn(f, f.a1(), 1);
        String b = receivedReturn(f, f.b1(), 1);
        closedChargeback(f.orderId(), f.adminToken(), paid(f.orderId()).subtract(new BigDecimal("50.00")));

        assertThat(releaseRefund(f.adminToken(), a, null).getStatusCode().value()).isEqualTo(200);
        assertRefused(releaseRefund(f.adminToken(), b, null), OVER_PAYMENT);

        assertThat(assertSent(1).get(0).amount()).isEqualByComparingTo("50.00");
        assertThat(returnRow(b).get("refund_claim_key")).isNull();
    }

    /** Brand A ships while the whole order is refunded: all money is back, the order goes on. */
    @Test
    void wholeOrderRefundedInACancelRace_nothingMoreIsSent() {
        Fixture f = paidTwoBrandOrder(null);
        doAnswer(call -> {
            assertThat(ship(f.brandAToken(), f.orderId()).getStatusCode().value()).isEqualTo(200);
            return call.callRealMethod();
        }).when(paymentProvider).refundPayment(any());
        assertThat(cancelWholeOrder(f).getStatusCode().value()).isEqualTo(409);

        assertThat(paymentStatus(f.orderId())).isEqualTo("REFUNDED");
        assertRefused(cancelItems(f.adminToken(), f.orderId(), List.of(f.b1())), WHOLE_ORDER_REFUNDED);
        assertThat(cancelWholeOrder(f).getStatusCode().value()).isEqualTo(409);

        assertThat(ship(f.brandBToken(), f.orderId()).getStatusCode().value()).isEqualTo(200);
        assertThat(adminSetStatus(f.adminToken(), f.orderId(), "DELIVERED").getStatusCode().value()).isEqualTo(200);
        String a = receivedReturn(new ReturnFixture(f.orderId(), f.brandAId(), f.brandBId(), f.a1(), f.a2(), f.b1(),
                f.adminToken(), f.customerToken(), f.brandAToken(), f.brandBToken()), f.a1(), 1);
        assertRefused(releaseRefund(f.adminToken(), a, null), WHOLE_ORDER_REFUNDED);

        assertSent(1);
    }

    @Test
    void secondRefundOfAFinishedItemClaim_isUnclearMoney() {
        Fixture f = paidTwoBrandOrder(null);
        assertThat(cancelItems(f.adminToken(), f.orderId(), List.of(f.a1())).getStatusCode().value()).isEqualTo(200);
        String second = paymentProvider.refundPayment(new RefundCommand(transactionIdOf(f.orderId()),
                new BigDecimal("119.00"), "r", "other", Map.of("claimKey", claimKeyOf(f.a1())))).refundId();

        webhook(f.orderId());

        assertThat(alerts(f.orderId())).singleElement()
                .satisfies(alert -> assertThat(alert).containsEntry("provider_reference", second));
    }

    /** Every reason applies at once; the admin reads the one that has to be settled first. */
    @Test
    void severalReasonsAtOnce_areNamedInAFixedOrder() {
        Fixture f = paidTwoBrandOrder(null);
        closedChargeback(f.orderId(), f.adminToken(), paid(f.orderId()));
        jdbc.update("INSERT INTO payment_alerts (order_id, type, provider_reference, amount, detected_at) "
                + "VALUES (?, 'EXTERNAL_REFUND', 're_x', 1.00, now())", f.orderId());
        jdbc.update("UPDATE orders SET cancel_claimed_at = now(), refund_transaction_id = 're_y' WHERE id = ?", f.orderId());

        assertRefused(cancelItems(f.adminToken(), f.orderId(), List.of(f.a1())), "Die Stornierung der ganzen "
                + "Bestellung ist noch nicht abgeschlossen. Das Geld kann schon zurückgegangen sein. Bitte nicht von "
                + "Hand erstatten, sondern zuerst diese Stornierung klären");
        jdbc.update("UPDATE orders SET cancel_claimed_at = NULL WHERE id = ?", f.orderId());
        assertRefused(cancelItems(f.adminToken(), f.orderId(), List.of(f.a1())), UNCLEAR);
        jdbc.update("UPDATE payment_alerts SET resolved_at = now() WHERE provider_reference = 're_x'");
        assertRefused(cancelItems(f.adminToken(), f.orderId(), List.of(f.a1())), WHOLE_ORDER_REFUNDED);
        jdbc.update("UPDATE orders SET refund_transaction_id = NULL WHERE id = ?", f.orderId());
        assertRefused(cancelItems(f.adminToken(), f.orderId(), List.of(f.a1())), OVER_PAYMENT);
        assertSent(0);
    }

    /** One session lives through a whole request, so the lock must not hand back what an earlier step read. */
    @Test
    void lockFresh_readsTheOrderAgain() {
        Fixture f = paidTwoBrandOrder(null);
        String status = transactionTemplate.execute(s -> {
            orderRepository.findById(f.orderId()).orElseThrow();
            jdbc.update("UPDATE orders SET status = 'MANUAL_REVIEW' WHERE id = ?", f.orderId());
            return orderLock.lockFresh(f.orderId()).getStatus().name();
        });
        assertThat(status).isEqualTo("MANUAL_REVIEW");
    }

    @Autowired OrderLock orderLock;
    @Autowired TransactionTemplate transactionTemplate;

    // ===== helpers =====

    private BigDecimal paid(long orderId) {
        return jdbc.queryForObject("SELECT amount FROM payments WHERE order_id = ?", BigDecimal.class, orderId);
    }

    /** The bank took this much back, and the admin has closed the alert. */
    private void closedChargeback(long orderId, String adminToken, BigDecimal amount) {
        mockPaymentStore.addChargeback(transactionIdOf(orderId), "chb_1", amount);
        webhook(orderId);
        long alertId = jdbc.queryForObject("SELECT id FROM payment_alerts WHERE provider_reference = 'chb_1'", Long.class);
        assertThat(rest.exchange("/admin/payment-alerts/" + alertId + "/resolve", HttpMethod.POST,
                new HttpEntity<>(Map.of("note", "gesehen"), auth(adminToken)), Map.class)
                .getStatusCode().value()).isEqualTo(200);
    }

    private ResponseEntity<Map> cancelWholeOrder(Fixture f) {
        return rest.exchange("/admin/orders/" + f.orderId() + "/cancel", HttpMethod.POST,
                new HttpEntity<>(Map.of("reason", "OTHER"), auth(f.adminToken())), Map.class);
    }

    private ReturnFixture twoBrandsDelivered() {
        seedCustomer();
        seedAdmin();
        BrandFixture a = seedBrand("BrandA", "brand-a", "0.18");
        BrandFixture b = seedBrand("BrandB", "brand-b", "0.18");
        long la = seedListing(a.brand(), a.user(), "50.00", 5);
        long lb = seedListing(b.brand(), b.user(), "50.00", 5);
        String admin = login("admin@it.local", "Admin123!");
        String customer = login("customer@it.local", "Customer123!");
        long oid = orderId(postOrder(customer, null, List.of(item(la, 2), item(lb, 2))));
        confirmPaid(oid);
        String brandA = login("brand-a@it.local", "Brand123!");
        String brandB = login("brand-b@it.local", "Brand123!");
        assertThat(ship(brandA, oid).getStatusCode().value()).isEqualTo(200);
        assertThat(ship(brandB, oid).getStatusCode().value()).isEqualTo(200);
        assertThat(adminSetStatus(admin, oid, "DELIVERED").getStatusCode().value()).isEqualTo(200);
        long itemA = itemIdOf(oid, la);
        return new ReturnFixture(oid, a.brand().getId(), b.brand().getId(), itemA, itemA, itemIdOf(oid, lb),
                admin, customer, brandA, brandB);
    }

    private static void assertRefused(ResponseEntity<Map> response, String message) {
        assertThat(response.getStatusCode().value()).as("%s", response.getBody()).isEqualTo(409);
        assertThat(response.getBody().get("message")).isEqualTo(message);
    }

    private static String alreadyRefunded(String refundId) {
        return "In Mollie gibt es dazu schon die Erstattung " + refundId
                + ". Bitte diese Erstattung erfassen statt die Freigabe zurückzunehmen";
    }

    private List<RefundCommand> assertSent(int times) {
        var sent = org.mockito.ArgumentCaptor.forClass(RefundCommand.class);
        verify(paymentProvider, atLeast(0)).refundPayment(sent.capture());
        verify(paymentProvider, times(times)).refundPayment(any());
        return sent.getAllValues();
    }

    private List<Map<String, Object>> alerts(long orderId) {
        return jdbc.queryForList("SELECT * FROM payment_alerts WHERE order_id = ?", orderId);
    }

    private void webhook(long orderId) {
        assertThat(rest.postForEntity("/webhooks/mollie?id=" + transactionIdOf(orderId), null, Void.class)
                .getStatusCode().value()).isEqualTo(200);
    }

    private void webhookArrivesDuringTheRefund(long orderId) {
        doAnswer(call -> {
            Object result = call.callRealMethod();
            webhook(orderId);
            return result;
        }).when(paymentProvider).refundPayment(any());
    }

    private void alertArrivesAfterTheQuestion(long orderId) {
        doAnswer(call -> {
            jdbc.update("INSERT INTO payment_alerts (order_id, type, provider_reference, amount, detected_at) "
                    + "VALUES (?, 'EXTERNAL_REFUND', 're_late', 50.00, now())", orderId);
            return List.of();
        }).when(paymentProvider).listReversals(anyString());
    }

    /** @return the ids of the refunds that really exist at the provider */
    private List<String> refundWorksButTheAnswerIsLost() {
        List<String> made = new java.util.ArrayList<>();
        doAnswer(call -> {
            made.add(((com.enunas.backend.payment.RefundResult) call.callRealMethod()).refundId());
            throw new PaymentException("read timed out");
        }).when(paymentProvider).refundPayment(any());
        return made;
    }

    private ResponseEntity<Map> reconcileReturn(ReturnFixture f, String returnNumber, String action, String refundId) {
        Map<String, Object> body = new HashMap<>();
        body.put("action", action);
        if (refundId != null) body.put("refundId", refundId);
        return rest.exchange("/admin/returns/" + returnNumber + "/reconcile-refund", HttpMethod.POST,
                new HttpEntity<>(body, auth(f.adminToken())), Map.class);
    }
}
