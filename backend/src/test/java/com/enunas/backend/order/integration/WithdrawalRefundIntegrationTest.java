package com.enunas.backend.order.integration;

import com.enunas.backend.exception.PaymentException;
import com.enunas.backend.exception.PaymentRejectedException;
import com.enunas.backend.payment.RefundCommand;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.http.HttpEntity;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpMethod;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.Callable;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.contains;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.atLeast;
import static org.mockito.Mockito.clearInvocations;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.doCallRealMethod;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;

/** The admin refunds exactly the chosen withdrawn items, once, also after the brand shipped the rest. */
@SuppressWarnings({"rawtypes", "unchecked"})
class WithdrawalRefundIntegrationTest extends AbstractReturnRefundIntegrationTest {

    private static int ip;

    // ===== choosing the items =====

    @Test
    void refund_ofConfirmedItem_refundsOnce() {
        Fixture f = paidTwoBrandOrder(null);
        long id = withdraw(f.orderId(), f.a1());
        notShipped(f.brandAToken(), f.orderId());

        ok(refund(f.adminToken(), id, false, f.a1()));

        assertSent("119.00"); // a2 and a3 remain, so no shipping
        assertThat(refunded(f.a1())).isTrue();
        assertThat(refunded(f.a2())).isFalse();
        conflict(refund(f.adminToken(), id, false, f.a1()));
        assertSent("119.00");
    }

    @Test
    void refund_ofUnansweredItem_is409_unlessAdminInsists() {
        Fixture f = paidTwoBrandOrder(null);
        long id = withdraw(f.orderId(), f.a1());

        ResponseEntity<Map> r = refund(f.adminToken(), id, false, f.a1());
        conflict(r);
        assertThat((String) r.getBody().get("message")).contains("Die Marke hat noch nicht geantwortet");
        assertSent();
        assertThat(open(f.a1())).isTrue();

        ok(refund(f.adminToken(), id, true, f.a1()));
        assertSent("119.00");
    }

    @Test
    void refund_ofBrandA_leavesSilentBrandBOpen() {
        Fixture f = paidTwoBrandOrder(null);
        long id = withdraw(f.orderId(), f.a1(), f.b1());
        notShipped(f.brandAToken(), f.orderId());

        conflict(refund(f.adminToken(), id, false, f.a1(), f.b1()));
        assertSent();
        assertThat(open(f.a1())).isTrue();

        ResponseEntity<Map> r = refund(f.adminToken(), id, false, f.a1());
        ok(r);
        assertThat(r.getBody()).containsEntry("refundOpen", true);
        assertThat(open(f.b1())).isTrue();
        assertSent("119.00");
    }

    @Test
    void refund_itemOfAnotherDeclaration_is400() {
        Fixture f = paidTwoBrandOrder(null);
        long first = withdraw(f.orderId(), f.a1());
        withdraw(f.orderId(), f.a2());

        assertThat(refund(f.adminToken(), first, true, f.a1(), f.a2()).getStatusCode().value()).isEqualTo(400);

        assertSent();
        assertThat(open(f.a1())).isTrue();
        assertThat(open(f.a2())).isTrue();
    }

    @Test
    void refund_emptyItemIds_is400() {
        Fixture f = paidTwoBrandOrder(null);
        long id = withdraw(f.orderId(), f.a1());

        assertThat(refund(f.adminToken(), id, true).getStatusCode().value()).isEqualTo(400);

        assertSent();
    }

    @Test
    void refund_asCustomerOrBrand_is403() {
        Fixture f = paidTwoBrandOrder(null);
        long id = withdraw(f.orderId(), f.a1());

        assertThat(refund(f.customerToken(), id, true, f.a1()).getStatusCode().value()).isEqualTo(403);
        assertThat(refund(f.brandAToken(), id, true, f.a1()).getStatusCode().value()).isEqualTo(403);

        assertSent();
    }

    // ===== shipped and delivered orders =====

    @Test
    void confirmedItem_isRefundable_afterBrandShippedTheRest() {
        Fixture f = paidTwoBrandOrder(null);
        long id = withdraw(f.orderId(), f.a1());
        notShipped(f.brandAToken(), f.orderId());
        ok(ship(f.brandAToken(), f.orderId()));

        ok(refund(f.adminToken(), id, false, f.a1()));

        assertSent("119.00");
        assertRecordedWithoutDrift(f);
    }

    @Test
    void confirmedItem_isRefundable_afterDelivery() {
        Fixture f = paidTwoBrandOrder(null);
        long id = withdraw(f.orderId(), f.a1());
        notShipped(f.brandAToken(), f.orderId());
        deliver(f);

        ok(refund(f.adminToken(), id, false, f.a1()));

        assertSent("119.00");
        assertRecordedWithoutDrift(f);
        assertThat(orderStatus(f.orderId())).isEqualTo("DELIVERED");
    }

    @Test
    void unconfirmedItem_ofShippedBrand_isStillRefused() {
        Fixture f = paidTwoBrandOrder(null);
        long id = withdraw(f.orderId(), f.b1());
        ok(rest.exchange("/brand/orders/" + f.orderId() + "/ship", HttpMethod.POST, new HttpEntity<>(
                Map.of("carrier", "DHL", "trackingNumber", "T-1", "withdrawnItemsShipped", true),
                auth(f.brandBToken())), Map.class));

        conflict(refund(f.adminToken(), id, true, f.b1()));

        assertSent();
        assertThat(open(f.b1())).isTrue();
    }

    @Test
    void shipAfterRefund_is409() {
        Fixture f = paidTwoBrandOrder(null);
        long id = withdraw(f.orderId(), f.b1());
        notShipped(f.brandBToken(), f.orderId());

        ok(refund(f.adminToken(), id, false, f.b1()));

        assertSent(new BigDecimal("100.00").add(shippingOf(f.orderId(), f.brandBId())).toPlainString());
        conflict(ship(f.brandBToken(), f.orderId()));
    }

    @Test
    void notShippedAnswer_afterRefund_is409() {
        Fixture f = paidTwoBrandOrder(null);
        long id = withdraw(f.orderId(), f.a1());
        ok(refund(f.adminToken(), id, true, f.a1()));

        conflict(postNotShipped(f.brandAToken(), f.orderId()));
    }

    @Test
    void lastOpenItem_afterReturnedRest_makesOrderRefunded() {
        Fixture f = paidTwoBrandOrder("SAVE10");
        long id = withdraw(f.orderId(), f.a1());
        notShipped(f.brandAToken(), f.orderId());
        deliver(f);
        ok(requestReturn(f.customerToken(), f.orderId(), null, null));
        for (long brandId : List.of(f.brandAId(), f.brandBId())) {
            String rn = returnNumberOf(f.orderId(), brandId);
            ok(approve(f.adminToken(), rn));
            ok(brandReceive(brandId == f.brandAId() ? f.brandAToken() : f.brandBToken(), rn));
            ok(releaseRefund(f.adminToken(), rn, null));
        }
        confirmRefunds(f.orderId());
        assertThat(orderStatus(f.orderId())).isNotEqualTo("REFUNDED");
        assertThat(usedCount("SAVE10")).isEqualTo(1);

        ok(refund(f.adminToken(), id, false, f.a1()));

        assertThat(orderStatus(f.orderId())).isEqualTo("REFUNDED");
        assertThat(paymentStatus(f.orderId())).isEqualTo("REFUNDED");
        assertThat(usedCount("SAVE10")).isZero();
        assertThat(sent().stream().map(RefundCommand::amount).reduce(BigDecimal.ZERO, BigDecimal::add))
                .isEqualByComparingTo(jdbc.queryForObject("SELECT amount FROM payments WHERE order_id = ?",
                        BigDecimal.class, f.orderId()));
    }

    // ===== money goes out once or not at all =====

    @Test
    void mollieRejects_itemStaysOpen_andNoCustomerMail() {
        Fixture f = paidTwoBrandOrder(null);
        long id = withdraw(f.orderId(), f.a1());
        notShipped(f.brandAToken(), f.orderId());
        ok(ship(f.brandAToken(), f.orderId()));
        doThrow(new PaymentRejectedException("422", null)).when(paymentProvider).refundPayment(any());

        assertThat(refund(f.adminToken(), id, false, f.a1()).getStatusCode().value()).isEqualTo(400);

        assertThat(open(f.a1())).isTrue();
        verify(emailService, never()).sendPlainTextEmail(eq("customer@it.local"), contains("storniert"), anyString());

        doCallRealMethod().when(paymentProvider).refundPayment(any());
        ok(refund(f.adminToken(), id, false, f.a1()));
        assertThat(refunded(f.a1())).isTrue();
    }

    @Test
    void openExternalRefundAlert_blocksRefund() {
        Fixture f = paidTwoBrandOrder(null);
        long id = withdraw(f.orderId(), f.a1());
        notShipped(f.brandAToken(), f.orderId());
        jdbc.update("INSERT INTO payment_alerts (order_id, type, provider_reference, amount, detected_at) "
                + "VALUES (?, 'EXTERNAL_REFUND', 're_hand', 119.00, now())", f.orderId());

        conflict(refund(f.adminToken(), id, false, f.a1()));

        assertSent();
        assertThat(open(f.a1())).isTrue();
    }

    @Test
    void twoClicksAtOnce_sendOneRefund() throws Exception {
        Fixture f = paidTwoBrandOrder(null);
        long id = withdraw(f.orderId(), f.a1());
        notShipped(f.brandAToken(), f.orderId());
        CountDownLatch start = new CountDownLatch(1);
        Callable<Integer> click = () -> {
            start.await();
            return refund(f.adminToken(), id, false, f.a1()).getStatusCode().value();
        };
        ExecutorService pool = Executors.newFixedThreadPool(2);
        Future<Integer> one = pool.submit(click);
        Future<Integer> two = pool.submit(click);
        start.countDown();

        assertThat(List.of(one.get(30, TimeUnit.SECONDS), two.get(30, TimeUnit.SECONDS)))
                .containsExactlyInAnyOrder(200, 409);
        pool.shutdown();
        assertSent("119.00");
    }

    /** Shipping belongs to the claim that emptied the brand; a released sibling claim must not take it again. */
    @Test
    void releasedClaim_doesNotTakeTheShippingAgain() {
        Fixture f = paidTwoBrandOrder(null);
        long id = withdraw(f.orderId(), f.a1(), f.a2(), f.a3());
        notShipped(f.brandAToken(), f.orderId());
        mollieTimesOut(f, id, f.a1());
        clearInvocations(paymentProvider);
        doCallRealMethod().when(paymentProvider).refundPayment(any());

        ok(refund(f.adminToken(), id, false, f.a2(), f.a3()));
        release(f, f.a1());
        ok(refund(f.adminToken(), id, false, f.a1()));

        BigDecimal shipping = shippingOf(f.orderId(), f.brandAId());
        assertSent(new BigDecimal("89.25").add(shipping).toPlainString(), "119.00");
        assertThat(shippingReversals(f)).isEqualTo(1);
    }

    @Test
    void releasedClaimThatCarriedTheShipping_sendsItOnceLater() {
        Fixture f = paidTwoBrandOrder(null);
        long id = withdraw(f.orderId(), f.a1(), f.a2(), f.a3());
        notShipped(f.brandAToken(), f.orderId());
        mollieTimesOut(f, id, f.a1());
        mollieTimesOut(f, id, f.a2(), f.a3()); // carries the shipping
        clearInvocations(paymentProvider);
        doCallRealMethod().when(paymentProvider).refundPayment(any());

        release(f, f.a1());
        ok(refund(f.adminToken(), id, false, f.a1()));
        release(f, f.a2());
        ok(refund(f.adminToken(), id, false, f.a2(), f.a3()));

        BigDecimal shipping = shippingOf(f.orderId(), f.brandAId());
        assertSent("119.00", new BigDecimal("89.25").add(shipping).toPlainString());
        assertThat(shippingReversals(f)).isEqualTo(1);
    }

    @Test
    void confirmedAndShippedItemInOneCall_is409() {
        Fixture f = paidTwoBrandOrder(null);
        withdraw(f.orderId(), f.a1());
        notShipped(f.brandAToken(), f.orderId());
        ok(ship(f.brandAToken(), f.orderId())); // a2 and a3 are on their way

        conflict(cancelItems(f.adminToken(), f.orderId(), List.of(f.a1(), f.a2())));

        assertSent();
        assertThat(open(f.a1())).isTrue();
        assertThat(open(f.a2())).isTrue();
    }

    @Test
    void secondBrandRejected_sameClickAgain_refundsEachBrandOnce() {
        Fixture f = paidTwoBrandOrder(null);
        long id = withdraw(f.orderId(), f.a1(), f.b1());
        notShipped(f.brandAToken(), f.orderId());
        notShipped(f.brandBToken(), f.orderId());
        List<BigDecimal> made = new ArrayList<>();
        int[] calls = {0};
        doAnswer(call -> {
            if (++calls[0] == 2) throw new PaymentRejectedException("422", null);
            Object result = call.callRealMethod();
            made.add(((RefundCommand) call.getArgument(0)).amount());
            return result;
        }).when(paymentProvider).refundPayment(any());

        assertThat(refund(f.adminToken(), id, false, f.a1(), f.b1()).getStatusCode().value()).isEqualTo(400);
        assertThat(made).hasSize(1);
        ok(refund(f.adminToken(), id, false, f.a1(), f.b1()));

        assertThat(made).usingElementComparator(BigDecimal::compareTo).containsExactlyInAnyOrder(
                new BigDecimal("119.00"), new BigDecimal("100.00").add(shippingOf(f.orderId(), f.brandBId())));
        assertThat(refunded(f.a1())).isTrue();
        assertThat(refunded(f.b1())).isTrue();
    }

    // ===== what the admin sees =====

    @Test
    void list_showsBrandAnswerAndReturn() {
        Fixture f = paidTwoBrandOrder(null);
        withdraw(f.orderId(), f.a1());
        notShipped(f.brandAToken(), f.orderId());
        deliver(f);
        withdraw(f.orderId(), f.b1());

        assertThat(listed(f, f.a1())).containsEntry("brandId", (int) f.brandAId())
                .containsEntry("notShippedConfirmed", true).containsEntry("status", "NOT_SHIPPED")
                .containsEntry("returnStatus", null);
        assertThat(listed(f, f.b1())).containsEntry("brandId", (int) f.brandBId())
                .containsEntry("notShippedConfirmed", false).containsEntry("returnStatus", "REQUESTED");
    }

    @Test
    void wholeOrderAlreadyRefunded_nothingMoreIsSent() {
        Fixture f = paidTwoBrandOrder(null);
        long id = withdraw(f.orderId(), f.a1());
        notShipped(f.brandAToken(), f.orderId());
        doAnswer(call -> {
            ok(ship(f.brandBToken(), f.orderId())); // the order can no longer be cancelled, but the refund goes out
            return call.callRealMethod();
        }).when(paymentProvider).refundPayment(any());
        conflict(rest.exchange("/admin/orders/" + f.orderId() + "/cancel", HttpMethod.POST,
                new HttpEntity<>(Map.of("reason", "OTHER"), auth(f.adminToken())), Map.class));
        assertThat(paymentStatus(f.orderId())).isEqualTo("REFUNDED");
        clearInvocations(paymentProvider);
        doCallRealMethod().when(paymentProvider).refundPayment(any());

        conflict(refund(f.adminToken(), id, false, f.a1()));

        assertSent();
        assertThat(open(f.a1())).isTrue();
    }

    @Test
    void refundAboveThePaidAmount_is409() {
        Fixture f = paidTwoBrandOrder(null);
        long id = withdraw(f.orderId(), f.a1(), f.b1());
        jdbc.update("UPDATE payments SET amount = 200.00 WHERE order_id = ?", f.orderId());
        ok(refund(f.adminToken(), id, true, f.a1()));

        conflict(refund(f.adminToken(), id, true, f.b1())); // 119.00 + 100.00 + shipping

        assertSent("119.00");
        assertThat(open(f.b1())).isTrue();
    }

    // ===== helpers =====

    private long withdraw(long orderId, Long... itemIds) {
        HttpHeaders h = new HttpHeaders();
        h.set("X-Forwarded-For", "192.0.2." + (++ip & 255));
        h.setContentType(MediaType.APPLICATION_JSON);
        String number = jdbc.queryForObject("SELECT order_number FROM orders WHERE id = ?", String.class, orderId);
        ResponseEntity<Map> r = rest.exchange("/public/withdrawals", HttpMethod.POST, new HttpEntity<>(
                Map.of("orderNumber", number, "email", "customer@it.local", "itemIds", List.of(itemIds)), h), Map.class);
        assertThat(r.getStatusCode().value()).isEqualTo(201);
        return ((Number) r.getBody().get("declarationId")).longValue();
    }

    private ResponseEntity<Map> postNotShipped(String token, long orderId) {
        return rest.exchange("/brand/orders/" + orderId + "/withdrawal/not-shipped", HttpMethod.POST,
                new HttpEntity<>(null, auth(token)), Map.class);
    }

    private void notShipped(String token, long orderId) {
        ok(postNotShipped(token, orderId));
    }

    private void deliver(Fixture f) {
        ok(ship(f.brandAToken(), f.orderId()));
        ok(ship(f.brandBToken(), f.orderId()));
        ok(adminSetStatus(f.adminToken(), f.orderId(), "DELIVERED"));
    }

    private ResponseEntity<Map> refund(String token, long declarationId, boolean withoutBrandAnswer, Long... itemIds) {
        return rest.exchange("/admin/withdrawals/" + declarationId + "/refund", HttpMethod.POST, new HttpEntity<>(
                Map.of("itemIds", List.of(itemIds), "withoutBrandAnswer", withoutBrandAnswer), auth(token)), Map.class);
    }

    /** The claim stays, its refund is unknown; it already counts as stuck, so it can be reconciled. */
    private void mollieTimesOut(Fixture f, long declarationId, Long... itemIds) {
        doThrow(new PaymentException("read timed out")).when(paymentProvider).refundPayment(any());
        conflict(refund(f.adminToken(), declarationId, false, itemIds));
        for (long id : itemIds) {
            jdbc.update("UPDATE order_items SET cancelled_at = now() - interval '10 minutes' WHERE id = ?", id);
        }
    }

    private void release(Fixture f, long itemId) {
        ok(reconcile(f.adminToken(), f.orderId(), claimKeyOf(itemId), "RELEASE", null));
    }

    private long shippingReversals(Fixture f) {
        return reversals(f.orderId()).stream()
                .filter(r -> ((String) r.get("external_reference_id")).endsWith(":SHIPPING")).count();
    }

    private static void ok(ResponseEntity<Map> r) {
        assertThat(r.getStatusCode().value()).as("%s", r.getBody()).isEqualTo(200);
    }

    private static void conflict(ResponseEntity<Map> r) {
        assertThat(r.getStatusCode().value()).as("%s", r.getBody()).isEqualTo(409);
    }

    private boolean refunded(long itemId) {
        return itemRow(itemId).get("refund_transaction_id") != null;
    }

    /** Neither refunded nor claimed. */
    private boolean open(long itemId) {
        return itemRow(itemId).get("cancelled_at") == null && !refunded(itemId);
    }

    private List<RefundCommand> sent() {
        ArgumentCaptor<RefundCommand> c = ArgumentCaptor.forClass(RefundCommand.class);
        verify(paymentProvider, atLeast(0)).refundPayment(c.capture());
        return c.getAllValues();
    }

    /** Exactly these amounts went to the provider, in this order; no argument means no refund at all. */
    private void assertSent(String... amounts) {
        assertThat(sent()).extracting(RefundCommand::amount).usingElementComparator(BigDecimal::compareTo)
                .containsExactly(List.of(amounts).stream().map(BigDecimal::new).toArray(BigDecimal[]::new));
    }

    private void assertRecordedWithoutDrift(Fixture f) {
        assertThat(reversals(f.orderId())).singleElement()
                .satisfies(r -> assertThat((BigDecimal) r.get("total_amount")).isEqualByComparingTo("-119.00"));
        for (long brandId : List.of(f.brandAId(), f.brandBId())) {
            assertThat(rest.exchange("/admin/reconciliation/" + brandId, HttpMethod.GET,
                    new HttpEntity<>(null, auth(f.adminToken())), Map.class).getBody()).containsEntry("clean", true);
        }
    }

    private Map<String, Object> listed(Fixture f, long itemId) {
        List<Map> declarations = (List<Map>) rest.exchange("/admin/withdrawals", HttpMethod.GET,
                new HttpEntity<>(null, auth(f.adminToken())), Map.class).getBody().get("content");
        return declarations.stream().flatMap(d -> ((List<Map<String, Object>>) d.get("items")).stream())
                .filter(i -> ((Number) i.get("itemId")).longValue() == itemId).findFirst().orElseThrow();
    }
}
