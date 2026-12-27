package com.enunas.backend.order.integration;

import com.enunas.backend.exception.PaymentRetryLaterException;
import com.enunas.backend.exception.PaymentException;
import com.enunas.backend.exception.PaymentRejectedException;
import com.enunas.backend.payment.RefundCommand;
import com.enunas.backend.payment.RefundResult;
import com.enunas.backend.payment.RefundStatusResult;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.HttpEntity;
import org.springframework.http.HttpMethod;
import org.springframework.http.ResponseEntity;
import org.springframework.transaction.support.TransactionTemplate;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.atomic.AtomicBoolean;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.doCallRealMethod;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;

/**
 * The cancellation of a whole order is stored as a claim before Mollie is asked. While it is open no
 * other refund of the order is sent, and an admin can always close it.
 */
@SuppressWarnings({"rawtypes", "unchecked"})
class WholeOrderCancelClaimIntegrationTest extends AbstractReturnRefundIntegrationTest {

    private static final String CANCEL_OPEN = "Die Stornierung der ganzen Bestellung ist noch nicht abgeschlossen. Das "
            + "Geld kann schon zurückgegangen sein. Bitte nicht von Hand erstatten, sondern zuerst diese "
            + "Stornierung klären";
    private static final String UNCLEAR_MONEY = "Für diese Bestellung ist schon Geld zurückgegangen, das noch nicht "
            + "geklärt ist. Es wurde nichts erstattet. Bitte zuerst unter „Zahlungswarnungen“ klären";
    private static final String NO_ANSWER = "Mollie konnte nicht geprüft werden. Es wurde nichts geändert und nichts "
            + "erstattet. Bitte in einigen Minuten erneut versuchen";

    @Test
    void whileTheRefundIsAtMollie_noOtherRefundOfTheOrderIsSent() {
        Fixture f = paidTwoBrandOrder(null);
        List<ResponseEntity<Map>> meanwhile = new ArrayList<>();
        AtomicBoolean first = new AtomicBoolean(true);   // without the claim the calls below get here too
        doAnswer(call -> {
            if (first.getAndSet(false)) {
                meanwhile.add(cancelItems(f.adminToken(), f.orderId(), List.of(f.a1())));
                meanwhile.add(cancelWholeOrder(f));
            }
            return call.callRealMethod();
        }).when(paymentProvider).refundPayment(any());

        assertThat(cancelWholeOrder(f).getStatusCode().value()).isEqualTo(200);

        assertThat(meanwhile).hasSize(2).allSatisfy(r -> assertRefused(r, CANCEL_OPEN));
        assertSent(1);
        assertThat(orderStatus(f.orderId())).isEqualTo("CANCELLED");
        assertThat(claimedAt(f.orderId())).isNull();
        assertThat(claimKeyOf(f.a1())).isNull();
    }

    /** The cancel waits for the order's lock and then sees the item claim that was stored meanwhile. */
    @Test
    void itemClaimStoredAtTheSameMoment_isSeenUnderTheLock() {
        Fixture f = paidTwoBrandOrder(null);

        CompletableFuture<ResponseEntity<Map>> cancel = transactionTemplate.execute(s -> {
            jdbc.queryForObject("SELECT id FROM orders WHERE id = ? FOR UPDATE", Long.class, f.orderId());
            claimViaJdbc(f.a1());
            var running = CompletableFuture.supplyAsync(() -> cancelWholeOrder(f));
            awaitSomeoneWaitsForALock();
            return running;
        });

        assertThat(cancel.join().getStatusCode().value()).isEqualTo(409);
        assertSent(0);
        assertThat(claimedAt(f.orderId())).isNull();
    }

    @Test
    void returnRefund_isRefusedWhileTheClaimIsOpen() {
        ReturnFixture f = deliveredOrder(null);
        String a = receivedReturn(f, f.a1(), 1);
        jdbc.update("UPDATE orders SET cancel_claimed_at = now() WHERE id = ?", f.orderId());

        assertRefused(releaseRefund(f.adminToken(), a, null), CANCEL_OPEN);

        assertSent(0);
        assertThat(returnRow(a).get("refund_claim_key")).isNull();
    }

    @Test
    void lostAnswer_keepsTheClaim_untilTheRefundIsRecorded() {
        Fixture f = paidTwoBrandOrder(null);
        int stock = stockOfItem(f.a1());
        List<String> made = refundWorksButTheAnswerIsLost();

        assertThat(cancelWholeOrder(f).getStatusCode().value()).isEqualTo(400);

        assertThat(orderStatus(f.orderId())).isEqualTo("PAID");
        assertThat(claimedAt(f.orderId())).isNotNull();
        assertThat(orderRow(f.orderId()).get("cancel_claim_key"))
                .isEqualTo("order-cancel-" + orderRow(f.orderId()).get("order_number"));
        assertRefused(cancelItems(f.adminToken(), f.orderId(), List.of(f.a1())), CANCEL_OPEN);
        assertThat(reconcileCancel(f, "RECORD", made.get(0)).getStatusCode().value())
                .as("younger than 5 minutes: may still be in flight").isEqualTo(409);
        ageClaim(f.orderId());
        assertThat(reconcileCancel(f, "RECORD", null).getStatusCode().value()).isEqualTo(400);
        assertThat(reconcileCancel(f, "RECORD", "re_wrong").getStatusCode().value()).isEqualTo(409);
        assertThat(claimedAt(f.orderId())).isNotNull();

        ResponseEntity<Map> recorded = reconcileCancel(f, "RECORD", made.get(0));

        assertThat(recorded.getStatusCode().value()).as("%s", recorded.getBody()).isEqualTo(200);
        assertThat(orderRow(f.orderId())).containsEntry("status", "CANCELLED")
                .containsEntry("refund_transaction_id", made.get(0))
                .containsEntry("cancellation_reason", "CUSTOMER_REQUEST")
                .containsEntry("cancellation_note", "angerufen")
                .containsEntry("cancelled_by_admin_email", "admin@it.local")
                .containsEntry("cancel_claimed_at", null).containsEntry("cancel_claim_key", null);
        assertThat(paymentStatus(f.orderId())).isEqualTo("REFUNDED");
        assertThat(stockOfItem(f.a1())).isEqualTo(stock + 1);
        assertThat(reversals(f.orderId())).isNotEmpty();
        assertSent(1);
    }

    /** RELEASE opens the way for a new refund, so it needs Mollie's word that none was made. */
    @Test
    void wrongRelease_isRefused() {
        Fixture f = paidTwoBrandOrder(null);
        List<String> made = refundWorksButTheAnswerIsLost();
        cancelWholeOrder(f);
        ageClaim(f.orderId());

        doThrow(new PaymentException("read timed out")).when(paymentProvider).listReversals(anyString());
        assertRefused(reconcileCancel(f, "RELEASE", null), NO_ANSWER);
        doCallRealMethod().when(paymentProvider).listReversals(anyString());
        assertRefused(reconcileCancel(f, "RELEASE", null), "In Mollie gibt es dazu schon die Erstattung " + made.get(0)
                + ". Bitte diese Erstattung erfassen statt die Freigabe zurückzunehmen");

        assertThat(claimedAt(f.orderId())).isNotNull();
    }

    @Test
    void noRefundAtMollie_release_thenTheCancelWorksAgain() {
        Fixture f = paidTwoBrandOrder(null);
        doThrow(new PaymentException("read timed out")).when(paymentProvider).refundPayment(any());
        assertThat(cancelWholeOrder(f).getStatusCode().value()).isEqualTo(400);
        doCallRealMethod().when(paymentProvider).refundPayment(any());
        assertRefused(cancelWholeOrder(f), CANCEL_OPEN);
        ageClaim(f.orderId());

        assertThat(reconcileCancel(f, "RELEASE", null).getStatusCode().value()).isEqualTo(200);

        assertThat(orderRow(f.orderId())).containsEntry("status", "PAID").containsEntry("cancel_claimed_at", null)
                .containsEntry("cancellation_reason", null).containsEntry("cancellation_note", null)
                .containsEntry("cancelled_by_admin_email", null);
        assertThat(cancelWholeOrder(f).getStatusCode().value()).isEqualTo(200);
        assertThat(orderStatus(f.orderId())).isEqualTo("CANCELLED");
        assertThat(paymentStatus(f.orderId())).isEqualTo("REFUNDED");
    }

    @Test
    void rejectedRefund_freesTheOrder() {
        Fixture f = paidTwoBrandOrder(null);
        doThrow(new PaymentRejectedException("balance too low", null)).when(paymentProvider).refundPayment(any());
        assertThat(cancelWholeOrder(f).getStatusCode().value()).isEqualTo(400);
        assertThat(claimedAt(f.orderId())).isNull();
        doCallRealMethod().when(paymentProvider).refundPayment(any());

        assertThat(cancelItems(f.adminToken(), f.orderId(), List.of(f.a1())).getStatusCode().value()).isEqualTo(200);
    }

    /** 400 and not 503: on 503 the website says that the refund may be out, and here it is certainly not. */
    @Test
    void rateLimit_is400_andFreesTheOrder() {
        Fixture f = paidTwoBrandOrder(null);
        doThrow(new PaymentRetryLaterException("429", null)).when(paymentProvider).refundPayment(any());

        assertThat(cancelWholeOrder(f).getStatusCode().value()).isEqualTo(400);

        assertThat(claimedAt(f.orderId())).isNull();
        assertThat(orderStatus(f.orderId())).isEqualTo("PAID");
    }

    @Test
    void record_refusesARefundThatIsAlreadyInTheLedger() {
        Fixture f = paidTwoBrandOrder(null);
        List<String> made = refundWorksButTheAnswerIsLost();
        cancelWholeOrder(f);
        ageClaim(f.orderId());
        updateLedger("UPDATE ledger_entries SET entry_type = 'REFUND_REVERSAL', external_reference_id = ? "
                + "WHERE id = (SELECT min(id) FROM ledger_entries)", made.get(0));

        assertRefused(reconcileCancel(f, "RECORD", made.get(0)), "Refund id " + made.get(0) + " is already recorded "
                + "against a different cancellation or return.");

        assertThat(claimedAt(f.orderId())).isNotNull();
        assertThat(orderStatus(f.orderId())).isEqualTo("PAID");
    }

    /** The refund was stopped in Mollie. Trying again gets the same dead refund back, and the admin must hear of it. */
    @Test
    void retryAnsweredWithAFailedRefund_alertsTheAdmin() {
        Fixture f = paidTwoBrandOrder(null);
        List<String> made = refundWorksButTheAnswerIsLost();
        cancelWholeOrder(f);
        doCallRealMethod().when(paymentProvider).refundPayment(any());
        mockPaymentStore.setRefundStatus(made.get(0), RefundStatusResult.Status.CANCELED);
        ageClaim(f.orderId());
        assertThat(reconcileCancel(f, "RELEASE", null).getStatusCode().value()).isEqualTo(200);

        assertThat(cancelWholeOrder(f).getStatusCode().value()).isEqualTo(200);

        assertThat(alerts(f.orderId())).singleElement().satisfies(alert -> assertThat(alert)
                .containsEntry("type", "ORDER_REFUND_FAILED").containsEntry("provider_reference", made.get(0)));
    }

    @Test
    void ownRefundInFlight_isNoAlert() {
        Fixture f = paidTwoBrandOrder(null);
        doAnswer(call -> {
            Object result = call.callRealMethod();
            assertThat(rest.postForEntity("/webhooks/mollie?id=" + transactionIdOf(f.orderId()), null, Void.class)
                    .getStatusCode().value()).isEqualTo(200);
            return result;
        }).when(paymentProvider).refundPayment(any());

        assertThat(cancelWholeOrder(f).getStatusCode().value()).isEqualTo(200);

        assertThat(alerts(f.orderId())).isEmpty();
    }

    @Test
    void dashboardRefund_webhookNotHereYet_nothingIsSent() {
        Fixture f = paidTwoBrandOrder(null);
        mockPaymentStore.addExternalRefund(transactionIdOf(f.orderId()), "re_1", new BigDecimal("20.00"));

        assertRefused(cancelWholeOrder(f), UNCLEAR_MONEY);

        assertSent(0);
        assertThat(claimedAt(f.orderId())).isNull();
    }

    /** A brand that has shipped cannot be stopped any more, so the system must accept it (owner's decision). */
    @Test
    void stuckClaim_doesNotStopShipping() {
        Fixture f = paidTwoBrandOrder(null);
        doThrow(new PaymentException("read timed out")).when(paymentProvider).refundPayment(any());
        cancelWholeOrder(f);
        ageClaim(f.orderId());

        assertThat(ship(f.brandAToken(), f.orderId()).getStatusCode().value()).isEqualTo(200);
        assertThat(orderStatus(f.orderId())).isEqualTo("PARTIALLY_SHIPPED");
        assertThat(adminSetStatus(f.adminToken(), f.orderId(), "SHIPPED").getStatusCode().value()).isEqualTo(200);
        assertThat(orderStatus(f.orderId())).isEqualTo("SHIPPED");
    }

    /** Shipped in the first minutes: the refund is recorded and the claim closed, the order is left to a human. */
    @Test
    void shippedBeforeTheRefundIsRecorded_claimIsClosedWithoutCancelling() {
        Fixture f = paidTwoBrandOrder(null);
        int stock = stockOfItem(f.a1());
        List<String> made = refundWorksButTheAnswerIsLost();
        cancelWholeOrder(f);
        assertThat(ship(f.brandAToken(), f.orderId()).getStatusCode().value()).isEqualTo(200);
        ageClaim(f.orderId());

        assertThat(reconcileCancel(f, "RECORD", made.get(0)).getStatusCode().value()).isEqualTo(409);

        assertThat(orderRow(f.orderId())).containsEntry("status", "PARTIALLY_SHIPPED")
                .containsEntry("refund_transaction_id", made.get(0)).containsEntry("cancel_claimed_at", null)
                .containsEntry("cancellation_reason", null);
        assertThat(paymentStatus(f.orderId())).isEqualTo("REFUNDED");
        assertThat(stockOfItem(f.a1())).isEqualTo(stock);
        assertThat(cancelItems(f.adminToken(), f.orderId(), List.of(f.b1())).getStatusCode().value()).isEqualTo(409);
        assertSent(1);
    }

    @Test
    void openClaim_isShownToTheAdmin_notToTheCustomer() {
        Fixture f = paidTwoBrandOrder(null);
        refundWorksButTheAnswerIsLost();
        cancelWholeOrder(f);

        Map admin = rest.exchange("/admin/orders/" + f.orderId(), HttpMethod.GET,
                new HttpEntity<>(null, auth(f.adminToken())), Map.class).getBody();
        Map customer = rest.exchange("/orders/" + f.orderId(), HttpMethod.GET,
                new HttpEntity<>(null, auth(f.customerToken())), Map.class).getBody();

        assertThat(admin.get("cancelClaimedAt")).isNotNull();
        assertThat(customer.get("cancelClaimedAt")).isNull();
        assertThat(customer.get("status")).isEqualTo("PAID");
        assertThat(customer.get("cancellationReason")).as("the order is not cancelled yet").isNull();
    }

    // ===== helpers =====

    @Autowired TransactionTemplate transactionTemplate;

    private void awaitSomeoneWaitsForALock() {
        long end = System.currentTimeMillis() + 20_000;
        while (jdbc.queryForObject("SELECT COUNT(*) FROM pg_locks WHERE NOT granted", Integer.class) == 0) {
            assertThat(System.currentTimeMillis()).as("the cancel never waited for the order").isLessThan(end);
            try {
                Thread.sleep(50);
            } catch (InterruptedException e) {
                throw new IllegalStateException(e);
            }
        }
    }

    private ResponseEntity<Map> cancelWholeOrder(Fixture f) {
        return rest.exchange("/admin/orders/" + f.orderId() + "/cancel", HttpMethod.POST,
                new HttpEntity<>(Map.of("reason", "CUSTOMER_REQUEST", "note", "angerufen"), auth(f.adminToken())),
                Map.class);
    }

    private ResponseEntity<Map> reconcileCancel(Fixture f, String action, String refundId) {
        Map<String, Object> body = new HashMap<>();
        body.put("action", action);
        if (refundId != null) body.put("refundId", refundId);
        return rest.exchange("/admin/orders/" + f.orderId() + "/cancel/reconcile", HttpMethod.POST,
                new HttpEntity<>(body, auth(f.adminToken())), Map.class);
    }

    private Object claimedAt(long orderId) {
        return orderRow(orderId).get("cancel_claimed_at");
    }

    private void ageClaim(long orderId) {
        jdbc.update("UPDATE orders SET cancel_claimed_at = now() - interval '10 minutes' WHERE id = ?", orderId);
    }

    /** @return the ids of the refunds that really exist at the provider */
    private List<String> refundWorksButTheAnswerIsLost() {
        List<String> made = new ArrayList<>();
        doAnswer(call -> {
            made.add(((RefundResult) call.callRealMethod()).refundId());
            throw new PaymentException("read timed out");
        }).when(paymentProvider).refundPayment(any());
        return made;
    }

    private static void assertRefused(ResponseEntity<Map> response, String message) {
        assertThat(response.getStatusCode().value()).as("%s", response.getBody()).isEqualTo(409);
        assertThat(response.getBody().get("message")).isEqualTo(message);
    }

    private void assertSent(int times) {
        verify(paymentProvider, times(times)).refundPayment(any(RefundCommand.class));
    }

    private List<Map<String, Object>> alerts(long orderId) {
        return jdbc.queryForList("SELECT * FROM payment_alerts WHERE order_id = ?", orderId);
    }
}
