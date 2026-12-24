package com.enunas.backend.order.integration;

import com.enunas.backend.discount.integration.AbstractDiscountIntegrationTest;
import com.enunas.backend.exception.PaymentException;
import com.enunas.backend.order.OrderExpiryService;
import com.enunas.backend.payment.PaymentDetails;
import com.enunas.backend.payment.PaymentProvider;
import com.enunas.backend.payment.RefundCommand;
import com.enunas.backend.user.EmailService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.HttpEntity;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpMethod;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import org.springframework.util.LinkedMultiValueMap;

import java.math.BigDecimal;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.atomic.AtomicBoolean;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.contains;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.doReturn;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;

/**
 * Mollie decides when an unpaid order is over, not our 30 minutes: a bank transfer takes days. The job
 * asks Mollie and the webhook reports the same facts, so both must lead to one outcome, once.
 */
class BankTransferOrderIntegrationTest extends AbstractDiscountIntegrationTest {

    private static final String WAITING = "wartet auf deine Überweisung";
    private static final String EXPIRED = "ist abgelaufen";
    private static final String CONFIRMED = "Bestellbestätigung";
    private static final String BRAND_MAIL = "Neue Bestellung";

    @Autowired OrderExpiryService orderExpiryService;
    @MockitoBean EmailService emailService;
    @MockitoSpyBean PaymentProvider paymentProvider;
    @MockitoSpyBean Clock clock;

    private String customerToken;
    private String adminToken;
    private BrandFixture brand;
    private long listing;

    @BeforeEach
    void shop() {
        seedCustomer();
        seedAdmin();
        brand = seedBrand("BrandA", "brand-a", "0.18");
        listing = seedListing(brand.brand(), brand.user(), "119.00", 5);
        customerToken = login("customer@it.local", "Customer123!");
        adminToken = login("admin@it.local", "Admin123!");
    }

    // ===== waiting =====

    @ParameterizedTest
    @ValueSource(strings = {"open", "pending"})
    void transfer_waitsForDays_andIsConfirmedOnceWhenTheMoneyArrives(String providerStatus) {
        long oid = placeOrder(null);
        assertThat(awaiting(customerToken, "/orders/" + oid)).isEqualTo(false);
        provider(oid, providerStatus, "banktransfer");

        runJobAfter(oid, Duration.ofMinutes(31));
        runJobAfter(oid, Duration.ofDays(5));

        assertThat(status(oid)).isEqualTo("PENDING");
        assertThat(awaiting(customerToken, "/orders/" + oid)).isEqualTo(true);
        assertThat(awaiting(adminToken, "/admin/orders/" + oid)).isEqualTo(true);
        assertThat(ledgerRows(oid)).isZero();
        assertThat(stock()).isEqualTo(5);
        mails(WAITING, 1);
        mails(BRAND_MAIL, 0);

        provider(oid, "paid", "banktransfer");
        webhook(oid);
        webhook(oid);

        assertThat(status(oid)).isEqualTo("PAID");
        assertThat(awaiting(customerToken, "/orders/" + oid)).isEqualTo(false);
        assertThat(orderPaymentRows(oid)).isEqualTo(1);
        assertThat(stock()).isEqualTo(4);
        mails(CONFIRMED, 1);
        mails(BRAND_MAIL, 1);
        mails(EXPIRED, 0);
    }

    @Test
    void waitingMail_namesOrderAndAmount() {
        long oid = placeOrder(null);
        provider(oid, "open", "banktransfer");

        runJobAfter(oid, Duration.ofMinutes(31));

        var html = org.mockito.ArgumentCaptor.forClass(String.class);
        verify(emailService).sendHtmlEmail(eq("customer@it.local"), contains(WAITING), html.capture());
        // The template engine writes € as an entity.
        assertThat(org.springframework.web.util.HtmlUtils.htmlUnescape(html.getValue())).contains((String) orderRow(oid).get("order_number")).contains("123,99 €");
    }

    @Test
    void pendingWebhook_startsTheWaiting_andTheJobDoesNotMailAgain() {
        long oid = placeOrder(null);
        provider(oid, "pending", "banktransfer");

        assertThat(webhook(oid)).isEqualTo(200);
        assertThat(awaiting(customerToken, "/orders/" + oid)).isEqualTo(true);
        webhook(oid);
        runJobAfter(oid, Duration.ofMinutes(31));

        assertThat(status(oid)).isEqualTo("PENDING");
        mails(WAITING, 1);
    }

    /** Mollie's page lets the customer go back and pick another method while the payment is open. */
    @Test
    void switchingTheMethod_isFollowed_andTheMailStillGoesOutOnce() {
        long oid = placeOrder(null);
        provider(oid, "open", "banktransfer");
        runJobAfter(oid, Duration.ofMinutes(31));
        assertThat(awaiting(customerToken, "/orders/" + oid)).isEqualTo(true);

        provider(oid, "open", "creditcard");
        runJobAfter(oid, Duration.ofHours(7));
        assertThat(awaiting(customerToken, "/orders/" + oid)).isEqualTo(false);
        assertThat(status(oid)).isEqualTo("PENDING");

        provider(oid, "open", "banktransfer");
        runJobAfter(oid, Duration.ofHours(14));
        assertThat(awaiting(customerToken, "/orders/" + oid)).isEqualTo(true);
        mails(WAITING, 1);
    }

    @Test
    void waitingOrder_isAskedAboutEverySixHours_notOnEveryRun() {
        long oid = placeOrder(null);
        provider(oid, "open", "banktransfer");
        Instant start = Instant.now();
        doReturn(start).when(clock).instant();
        backdate(oid, Duration.ofMinutes(31));

        assertThat(orderExpiryService.cancelExpiredPendingOrders()).isTrue();
        doReturn(start.plus(Duration.ofHours(6)).minusSeconds(1)).when(clock).instant();
        assertThat(orderExpiryService.cancelExpiredPendingOrders()).as("still waiting").isTrue();
        verify(paymentProvider, times(1)).getPaymentDetails(paymentId(oid));

        doReturn(start.plus(Duration.ofHours(6))).when(clock).instant();
        orderExpiryService.cancelExpiredPendingOrders();
        verify(paymentProvider, times(2)).getPaymentDetails(paymentId(oid));
    }

    /** Mollie would still take the money, so cancelling here could charge a customer for nothing. */
    @Test
    void openPaymentWithoutAMethod_isKeptUntilMollieEndsIt() {
        long oid = placeOrder(null);

        runJobAfter(oid, Duration.ofMinutes(31));
        assertThat(status(oid)).isEqualTo("PENDING");
        assertThat(awaiting(customerToken, "/orders/" + oid)).isEqualTo(false);
        mails(WAITING, 0);

        provider(oid, "expired", null);
        runJobAfter(oid, Duration.ofDays(1));
        assertThat(status(oid)).isEqualTo("CANCELLED");
        mails(EXPIRED, 1);
    }

    // ===== over =====

    @ParameterizedTest
    @ValueSource(strings = {"expired", "canceled", "failed"})
    void endedPayment_cancelsOnce_whetherWebhookOrJobComesFirst(String providerStatus) {
        createAdminDiscount(adminToken, Map.of("code", "WAIT10", "percent", 0.10));
        placeOrder("WAIT10");
        long oid = placeOrder("WAIT10");
        provider(oid, "open", "banktransfer");
        runJobAfter(oid, Duration.ofMinutes(31));
        assertThat(usedCount("WAIT10")).isEqualTo(2);

        provider(oid, providerStatus, "banktransfer");
        assertThat(webhook(oid)).isEqualTo(200);
        assertThat(webhook(oid)).isEqualTo(200);
        runJobAfter(oid, Duration.ofDays(14));

        assertThat(status(oid)).isEqualTo("CANCELLED");
        assertThat(awaiting(customerToken, "/orders/" + oid)).isEqualTo(false);
        assertThat(usedCount("WAIT10")).isEqualTo(1);
        assertThat(ledgerRows(oid)).isZero();
        mails(EXPIRED, 1);
    }

    @Test
    void abandonedCardPayment_isCancelledByTheJob() {
        long oid = placeOrder(null);
        provider(oid, "expired", "creditcard");

        runJobAfter(oid, Duration.ofMinutes(31));

        assertThat(status(oid)).isEqualTo("CANCELLED");
        mails(EXPIRED, 1);
    }

    @Test
    void orderWithoutAProviderPayment_isCancelledWithoutAskingMollie() {
        long oid = placeOrder(null);
        jdbc.update("UPDATE payments SET transaction_id = NULL WHERE order_id = ?", oid);

        runJobAfter(oid, Duration.ofMinutes(31));

        assertThat(status(oid)).isEqualTo("CANCELLED");
        mails(EXPIRED, 1);
        verify(paymentProvider, never()).getPaymentDetails(any());
    }

    // ===== doubt =====

    @Test
    void mollieUnreachable_keepsTheOrder_asksAgainNextRun_andStillHandlesTheOthers() {
        long oid = placeOrder(null);
        long other = placeOrder(null);
        provider(other, "expired", null);
        backdate(other, Duration.ofMinutes(31));
        doThrow(new PaymentException("HTTP 429")).when(paymentProvider).getPaymentDetails(paymentId(oid));

        runJobAfter(oid, Duration.ofMinutes(31));
        assertThat(status(oid)).isEqualTo("PENDING");
        assertThat(status(other)).isEqualTo("CANCELLED");

        assertThat(orderExpiryService.cancelExpiredPendingOrders()).isTrue();
        verify(paymentProvider, times(2)).getPaymentDetails(paymentId(oid));
        assertThat(status(oid)).isEqualTo("PENDING");
    }

    @Test
    void lostPaidWebhook_isFoundByTheJob_outsideAnyTransaction() {
        long oid = placeOrder(null);
        provider(oid, "paid", "banktransfer");
        AtomicBoolean inTransaction = new AtomicBoolean();
        doAnswer(call -> {
            inTransaction.set(TransactionSynchronizationManager.isActualTransactionActive());
            return call.callRealMethod();
        }).when(paymentProvider).getPaymentDetails(anyString());

        runJobAfter(oid, Duration.ofDays(5));

        assertThat(status(oid)).isEqualTo("PAID");
        assertThat(orderPaymentRows(oid)).isEqualTo(1);
        mails(CONFIRMED, 1);
        assertThat(inTransaction).isFalse();
    }

    @Test
    void paidWithAnotherAmount_isNotConfirmedByTheJob() {
        long oid = placeOrder(null);
        doReturn(new PaymentDetails("paid", "banktransfer", new BigDecimal("1.00"), null))
                .when(paymentProvider).getPaymentDetails(paymentId(oid));

        runJobAfter(oid, Duration.ofMinutes(31));

        assertThat(status(oid)).isEqualTo("PENDING");
        assertThat(ledgerRows(oid)).isZero();
    }

    // ===== job and webhook at the same time =====

    /** Mollie answers "expired", and before the job takes the lock the order gets paid. */
    @Test
    void paidWhileTheJobHoldsAnOldAnswer_staysPaid() {
        long oid = placeOrder(null);
        doAnswer(call -> {
            confirmPaid(oid);
            return new PaymentDetails("expired", null, new BigDecimal("123.99"), null);
        }).when(paymentProvider).getPaymentDetails(paymentId(oid));

        runJobAfter(oid, Duration.ofMinutes(31));

        assertThat(status(oid)).isEqualTo("PAID");
        mails(EXPIRED, 0);
        mails(CONFIRMED, 1);
    }

    @Test
    void jobAndPaidWebhookTogether_confirmOnce() throws Exception {
        long oid = placeOrder(null);
        String pid = paymentId(oid);
        provider(oid, "paid", "banktransfer");
        backdate(oid, Duration.ofMinutes(31));
        CountDownLatch bothAsked = new CountDownLatch(2);
        doAnswer(call -> {
            bothAsked.countDown();
            bothAsked.await(10, java.util.concurrent.TimeUnit.SECONDS);
            return call.callRealMethod();
        }).when(paymentProvider).getPaymentDetails(pid);

        ExecutorService pool = Executors.newFixedThreadPool(2);
        try {
            Future<?> job = pool.submit(orderExpiryService::cancelExpiredPendingOrders);
            Future<Integer> hook = pool.submit(() -> webhook(oid));
            job.get();
            assertThat(hook.get()).isEqualTo(200);
        } finally {
            pool.shutdown();
        }

        assertThat(status(oid)).isEqualTo("PAID");
        assertThat(orderPaymentRows(oid)).isEqualTo(1);
        assertThat(stock()).isEqualTo(4);
        mails(CONFIRMED, 1);
    }

    // ===== admin =====

    @Test
    void adminCancelsAWaitingOrder_laterMoneyIsRefundedOnce() {
        long oid = placeOrder(null);
        provider(oid, "open", "banktransfer");
        runJobAfter(oid, Duration.ofMinutes(31));

        ResponseEntity<Map> cancelled = rest.exchange("/admin/orders/" + oid + "/cancel", HttpMethod.POST,
                new HttpEntity<>(Map.of("reason", "CUSTOMER_REQUEST"), auth(adminToken)), Map.class);
        assertThat(cancelled.getStatusCode().is2xxSuccessful()).as("cancel: %s", cancelled.getBody()).isTrue();
        assertThat(awaiting(customerToken, "/orders/" + oid)).isEqualTo(false);

        provider(oid, "paid", "banktransfer");
        assertThat(webhook(oid)).isEqualTo(200);
        assertThat(webhook(oid)).isEqualTo(200);

        assertThat(status(oid)).isEqualTo("CANCELLED");
        verify(paymentProvider, times(1)).refundPayment(any(RefundCommand.class));
        assertThat(jdbc.queryForObject("SELECT status FROM payments WHERE order_id = ?", String.class, oid))
                .isEqualTo("REFUNDED");
        assertThat(ledgerRows(oid)).isZero();
        assertThat(stock()).isEqualTo(5);
    }

    // ===== helpers =====

    private long placeOrder(String discountCode) {
        return orderId(postOrder(customerToken, discountCode, List.of(item(listing, 1))));
    }

    private String paymentId(long oid) {
        return jdbc.queryForObject("SELECT transaction_id FROM payments WHERE order_id = ?", String.class, oid);
    }

    private void provider(long oid, String status, String method) {
        mockPaymentStore.setProviderState(paymentId(oid), status, method);
    }

    private void backdate(long oid, Duration age) {
        jdbc.update("UPDATE orders SET created_at = ? WHERE id = ?", java.time.LocalDateTime.now().minus(age), oid);
    }

    /** Runs the job as if the order had been placed {@code age} ago. */
    private void runJobAfter(long oid, Duration age) {
        backdate(oid, age);
        doReturn(Instant.now().plus(age)).when(clock).instant();
        orderExpiryService.cancelExpiredPendingOrders();
    }

    @SuppressWarnings("rawtypes")
    private int webhook(long oid) {
        var headers = new HttpHeaders();
        headers.setContentType(MediaType.APPLICATION_FORM_URLENCODED);
        var form = new LinkedMultiValueMap<String, String>();
        form.add("id", paymentId(oid));
        return rest.exchange("/webhooks/mollie", HttpMethod.POST, new HttpEntity<>(form, headers), Map.class)
                .getStatusCode().value();
    }

    @SuppressWarnings("rawtypes")
    private Object awaiting(String token, String path) {
        ResponseEntity<Map> resp = rest.exchange(path, HttpMethod.GET, new HttpEntity<>(null, auth(token)), Map.class);
        assertThat(resp.getStatusCode().is2xxSuccessful()).as("get order: %s", resp.getBody()).isTrue();
        return resp.getBody().get("awaitingBankTransfer");
    }

    private String status(long oid) {
        return (String) orderRow(oid).get("status");
    }

    private int ledgerRows(long oid) {
        return jdbc.queryForObject("SELECT COUNT(*) FROM ledger_entries WHERE order_id = ?", Integer.class, oid);
    }

    private int orderPaymentRows(long oid) {
        return jdbc.queryForObject("SELECT COUNT(*) FROM ledger_entries WHERE order_id = ?"
                + " AND entry_type = 'ORDER_PAYMENT'", Integer.class, oid);
    }

    private int stock() {
        return jdbc.queryForObject("SELECT stock_quantity FROM product_variants", Integer.class);
    }

    private void mails(String subjectPart, int count) {
        verify(emailService, times(count)).sendHtmlEmail(anyString(), contains(subjectPart), anyString());
    }
}
