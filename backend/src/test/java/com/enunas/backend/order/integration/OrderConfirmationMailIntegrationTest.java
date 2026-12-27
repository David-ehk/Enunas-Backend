package com.enunas.backend.order.integration;

import com.enunas.backend.brandpartner.brandshippingprofile.BrandShippingProfile;
import com.enunas.backend.brandpartner.brandshippingprofile.BrandShippingProfileRepository;
import com.enunas.backend.discount.integration.AbstractDiscountIntegrationTest;
import com.enunas.backend.exception.PaymentDeclinedException;
import com.enunas.backend.exception.PaymentException;
import com.enunas.backend.order.OrderConfirmationMail;
import com.enunas.backend.order.OrderStatus;
import com.enunas.backend.payment.PaymentDetails;
import com.enunas.backend.payment.PaymentProvider;
import com.enunas.backend.payment.PaymentResult;
import com.enunas.backend.payment.RefundResult;
import com.enunas.backend.user.EmailService;
import com.enunas.backend.user.EmailTemplates;
import com.enunas.backend.user.User;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.springframework.http.HttpEntity;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpMethod;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean;
import org.springframework.util.LinkedMultiValueMap;
import org.springframework.web.util.HtmlUtils;

import java.io.IOException;
import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.LocalDateTime;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.stream.IntStream;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.contains;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.clearInvocations;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.doReturn;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mockingDetails;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;

/**
 * The mail that accepts the order goes out once, when the payment is confirmed, and carries what
 * § 312f BGB asks for. Run with {@code -DemailPreviewDir=<dir>} to get its HTML.
 */
@ExtendWith(OutputCaptureExtension.class)
@SuppressWarnings("rawtypes")
class OrderConfirmationMailIntegrationTest extends AbstractDiscountIntegrationTest {

    private static final String ACCEPTED =
            "an. Mit dem Zugang dieser E-Mail ist der Kaufvertrag zustande gekommen.";
    private static final String MARKER = "EMAIL_DELIVERY_FAILURE type=order-confirmation";

    @Autowired OrderConfirmationMail orderConfirmationMail;
    @Autowired BrandShippingProfileRepository brandShippingProfileRepository;
    @MockitoBean EmailService emailService;
    @MockitoSpyBean PaymentProvider paymentProvider;
    @MockitoSpyBean EmailTemplates templates;

    private String customerToken;
    private BrandFixture brand;
    private long listing;

    @BeforeEach
    void shop() {
        seedCustomer();
        brand = seedBrand("BrandA", "brand-a", "0.18");
        listing = seedListing(brand.brand(), brand.user(), "119.00", 5);
        customerToken = login("customer@it.local", "Customer123!");
    }

    // ===== when it is sent =====

    /** The method Mollie reports counts, not the button. Mollie calls an Apple Pay payment "creditcard". */
    @ParameterizedTest
    @CsvSource({"HOSTED,creditcard,Kreditkarte", "HOSTED,applepay,Apple Pay", "HOSTED,paypal,PayPal",
            "HOSTED,klarna,Klarna", "HOSTED,paybybank,Pay by Bank", "HOSTED,banktransfer,Überweisung",
            "HOSTED,somethingnew,Online-Zahlung", "HOSTED,,Online-Zahlung", "PAYPAL,,PayPal",
            "PAYPAL,creditcard,Kreditkarte", "APPLE_PAY,creditcard,Apple Pay"})
    void oneMailOncePaid_namesTheMethodReallyUsed(String button, String method, String label) {
        ResponseEntity<Map> order = post(button, List.of(item(listing, 1)));

        assertThat(order.getStatusCode().value()).isEqualTo(201);
        assertThat(orderMails()).as("before the payment").isEmpty();

        String paymentId = transactionId();
        mockPaymentStore.setProviderState(paymentId, "paid", method);
        assertThat(webhook(paymentId)).isEqualTo(200);
        assertThat(webhook(paymentId)).isEqualTo(200);

        assertThat(status()).isEqualTo("PAID");
        String number = (String) order.getBody().get("orderNumber");
        Mail mail = theOrderMail();
        assertThat(mail.reference()).isEqualTo(number);
        assertThat(mail.to()).isEqualTo("customer@it.local");
        assertThat(mail.subject()).isEqualTo("Bestellbestätigung " + number);
        assertThat(mail.attachments()).containsExactly("AGB-Enunas.pdf", "Widerrufsbelehrung-Enunas.pdf");
        assertThat(mail.text()).contains("Wir nehmen deine Bestellung " + number + " " + ACCEPTED, "123,99 €",
                "Zahlungsart", ">" + label + "<")
                .doesNotContain("Kommt die Zahlung nicht zustande");
    }

    @Test
    void parallelNotifications_oneMail() throws Exception {
        post("HOSTED", List.of(item(listing, 1)));
        String paymentId = transactionId();
        mockPaymentStore.setProviderState(paymentId, "paid", "creditcard");

        try (ExecutorService pool = Executors.newFixedThreadPool(4)) {
            CountDownLatch start = new CountDownLatch(1);
            List<Future<Integer>> answers = IntStream.range(0, 4).mapToObj(i -> pool.submit(() -> {
                start.await();
                return webhook(paymentId);
            })).toList();
            start.countDown();
            for (Future<Integer> answer : answers) answer.get();
        }

        assertThat(status()).isEqualTo("PAID");
        assertThat(orderMails()).hasSize(1);
    }

    @Test
    void adminMarksAsPaid_oneMail() {
        long id = orderId(post("HOSTED", List.of(item(listing, 1))));
        User admin = seedAdmin();
        SecurityContextHolder.getContext().setAuthentication(
                new UsernamePasswordAuthenticationToken(admin, null, admin.getAuthorities()));
        try {
            orderService.updateOrderStatus(id, OrderStatus.PAID);
            orderService.updateOrderStatus(id, OrderStatus.PAID);
        } finally {
            SecurityContextHolder.clearContext();
        }

        assertThat(orderMails()).hasSize(1);
    }

    /** Before V69 the mail went out with the order, so the payment must not send a second one. */
    @Test
    void orderFromBeforeTheDeploy_getsNoSecondMail() {
        post("HOSTED", List.of(item(listing, 1)));
        jdbc.update("UPDATE payments SET confirmation_mail_due = DEFAULT");

        pay();

        assertThat(status()).isEqualTo("PAID");
        assertThat(orderMails()).isEmpty();
        paidMinutesAgo(31);
        orderConfirmationMail.sendOverdue();
        assertThat(orderMails()).isEmpty();
    }

    // ===== a mail that got lost =====

    @Test
    void neverHandedOver_isSentAgainOnceItIsOverdue() {
        post("HOSTED", List.of(item(listing, 1)));
        pay();
        clearInvocations(emailService);

        paidMinutesAgo(5);   // the first attempts may still be running
        orderConfirmationMail.sendOverdue();
        assertThat(orderMails()).isEmpty();

        paidMinutesAgo(31);
        orderConfirmationMail.sendOverdue();
        assertThat(orderMails()).hasSize(1);
    }

    /** Terms § 2: 24 hours after the payment without a confirmation, the customer is no longer bound. */
    @Test
    void notSentAfter24Hours() {
        post("HOSTED", List.of(item(listing, 1)));
        pay();
        clearInvocations(emailService);
        paidMinutesAgo(24 * 60 + 1);

        orderConfirmationMail.sendOverdue();

        assertThat(orderMails()).isEmpty();
    }

    @Test
    void handedOver_isNeverSentAgain() {
        post("HOSTED", List.of(item(listing, 1)));
        pay();
        theOrderMail().afterSent().run();
        paidMinutesAgo(31);

        orderConfirmationMail.sendOverdue();

        assertThat(orderMails()).hasSize(1);
    }

    @Test
    void overdue_skipsUnpaidAndCancelledOrders() {
        post("HOSTED", List.of(item(listing, 1)));
        paidMinutesAgo(31);
        orderConfirmationMail.sendOverdue();
        jdbc.update("UPDATE orders SET status = 'CANCELLED'");
        orderConfirmationMail.sendOverdue();

        assertThat(orderMails()).isEmpty();
    }

    @Test
    void declinedApplePay_noMail() {
        doThrow(new PaymentDeclinedException("declined", null)).when(paymentProvider).createPayment(any());

        assertThat(post("APPLE_PAY", List.of(item(listing, 1))).getStatusCode().is4xxClientError()).isTrue();

        assertThat(status()).isEqualTo("CANCELLED");
        assertThat(orderMails()).isEmpty();
    }

    @Test
    void mollieDown_noMail() {
        loseTheAnswer("HOSTED");

        assertThat(orderMails()).isEmpty();
    }

    @Test
    void webhookBeforeTheCheckout_oneMail() {
        doAnswer(call -> {
            mollieSaysPaid();
            assertThat(webhook("tr_1")).isEqualTo(200);
            return new PaymentResult("tr_1", null);
        }).when(paymentProvider).createPayment(any());

        assertThat(post("APPLE_PAY", List.of(item(listing, 1))).getStatusCode().value()).isEqualTo(201);

        assertThat(status()).isEqualTo("PAID");
        assertThat(orderMails()).hasSize(1);
    }

    @Test
    void lostAnswer_paidWebhookSendsIt() {
        loseTheAnswer("APPLE_PAY");
        mollieSaysPaid();

        assertThat(webhook("tr_1")).isEqualTo(200);
        assertThat(status()).isEqualTo("PAID");
        assertThat(theOrderMail().text()).contains(ACCEPTED);

        assertThat(webhook("tr_1")).isEqualTo(200);
        assertThat(orderMails()).hasSize(1);
    }

    @Test
    void paidAfterTheOrderWasCancelled_noOrderMail() {
        loseTheAnswer("APPLE_PAY");
        jdbc.update("UPDATE orders SET status = 'CANCELLED'");
        mollieSaysPaid();
        doReturn(new RefundResult("re_1")).when(paymentProvider).refundPayment(any());

        assertThat(webhook("tr_1")).isEqualTo(200);

        assertThat(orderMails()).isEmpty();
        verify(emailService, times(1)).sendPlainTextEmail(eq("customer@it.local"), contains("wird erstattet"), anyString());
    }

    @Test
    void soldOutWhenTheMoneyArrives_onlyTheRefundMail() {
        post("HOSTED", List.of(item(listing, 1)));
        jdbc.update("UPDATE product_variants SET stock_quantity = 0");

        pay();

        assertThat(status()).isEqualTo("CANCELLED");
        assertThat(orderMails()).isEmpty();
        verify(emailService, times(1)).sendPlainTextEmail(eq("customer@it.local"), contains("wird erstattet"), anyString());
    }

    @ParameterizedTest
    @ValueSource(strings = {"expired", "failed", "canceled"})
    void paymentFails_noOrderMail(String providerStatus) {
        post("HOSTED", List.of(item(listing, 1)));
        mockPaymentStore.setProviderState(transactionId(), providerStatus, null);

        assertThat(webhook(transactionId())).isEqualTo(200);

        assertThat(status()).isEqualTo("CANCELLED");
        assertThat(orderMails()).isEmpty();
        verify(emailService).sendHtmlEmail(eq("customer@it.local"), contains("ist abgelaufen"), anyString());
    }

    @Test
    void buildFails_theOrderIsStillPaid_andTheMailIsSentLater(CapturedOutput log) {
        post("HOSTED", List.of(item(listing, 1)));
        doThrow(new IllegalStateException("broken")).doCallRealMethod()
                .when(templates).render(eq("order-confirmation"), any());

        pay();

        assertThat(status()).isEqualTo("PAID");
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM ledger_entries WHERE entry_type = 'ORDER_PAYMENT'",
                Integer.class)).isEqualTo(1);
        assertThat(orderMails()).isEmpty();
        assertThat(log).contains(MARKER);

        paidMinutesAgo(31);
        orderConfirmationMail.sendOverdue();
        assertThat(orderMails()).hasSize(1);
    }

    // ===== what it says =====

    @Test
    void twoBrands() {
        shippingProfile(brand, "5.00", 3);
        BrandFixture other = seedBrand("<b>B</b>", "brand-b", "0.18");
        shippingProfile(other, "0.00", null);
        long otherListing = seedListing(other.brand(), other.user(), "50.00", 5);
        jdbc.update("UPDATE products SET material = '100 % Baumwolle'"
                + " WHERE id = (SELECT product_id FROM listings WHERE id = ?)", listing);

        post("HOSTED", List.of(item(listing, 2), item(otherListing, 1)));
        pay();

        Mail mail = theOrderMail();
        assertThat(mail.text()).contains(
                "Black · Größe M · Material: 100 % Baumwolle · Lieferzeit: höchstens 3 Werktage<",
                "Black · Größe M · Material: keine Angabe der Marke · Lieferzeit: 2–7 Werktage<",
                ">2× ", "Versand je Marke", ">BrandA<", "Lieferadresse", "John Doe<br>Hauptstrasse 1<br>10115 Berlin<br>DE");
        assertThat(mail.html()).contains(">5,00 &euro;<", ">Kostenlos<", ">&lt;b&gt;B&lt;/b&gt;<")
                .doesNotContain(">0,00 &euro;<", "<b>B");
    }

    @Test
    void namesTheDayOfTheOrder_andShowsTheImage() {
        long id = orderId(post("HOSTED", List.of(item(listing, 1))));
        // Stored in UTC; in Berlin this is already the 20th.
        jdbc.update("UPDATE orders SET created_at = TIMESTAMP '2026-12-19 23:30:00' WHERE id = ?", id);
        jdbc.update("UPDATE order_items SET variant_snapshot_image_key = 'products/1.jpg' WHERE order_id = ?", id);

        pay();

        assertThat(theOrderMail().text()).contains("20. Dezember 2026",
                "<img src=\"http://localhost:1/cdn/products/1.jpg\"");
    }

    @Test
    void containsSellerAndWarranty() {
        shippingProfile(brand, "4.99", 1);

        post("HOSTED", List.of(item(listing, 1)));
        pay();

        assertThat(theOrderMail().text()).contains("Lieferzeit: höchstens 1 Werktag<",
                ">Enunas<br>Appenzellerstr. 113<br>81475 München",
                "Telefon: +49 176 40484134", "E-Mail: info@enunas.com",
                "Im Anhang findest du unsere AGB und die Widerrufsbelehrung mit dem Muster-Widerrufsformular.",
                "Gesetzliche Gewährleistung: mindestens 2 Jahre", "src=\"cid:gesetzliche-gewaehrleistung.jpg\"")
                .doesNotContain("Versand je Marke");
    }

    /** Gmail cuts longer mails; the attachments do not count. */
    @Test
    void mailIsBelow100KB() throws IOException {
        List<Map<String, Object>> items = IntStream.range(0, 5)
                .mapToObj(i -> item(seedListing(brand.brand(), brand.user(), "20.00", 5), 1)).toList();
        long id = orderId(post("HOSTED", items));
        jdbc.update("UPDATE order_items SET variant_snapshot_image_key = 'products/1.jpg' WHERE order_id = ?", id);

        pay();

        String html = theOrderMail().html();
        assertThat(html.getBytes(StandardCharsets.UTF_8).length).isLessThan(100 * 1024);
        String previewDir = System.getProperty("emailPreviewDir");
        if (previewDir != null) {
            Files.createDirectories(Path.of(previewDir));
            Files.writeString(Path.of(previewDir, "order-confirmation-real.html"), html);
        }
    }

    // ===== helpers =====

    private record Mail(String reference, String to, String subject, String html, List<String> attachments,
                        Runnable afterSent) {
        /** The template engine writes umlauts and € as entities. */
        String text() {
            return HtmlUtils.htmlUnescape(html);
        }
    }

    @SuppressWarnings("unchecked")
    private List<Mail> orderMails() {
        return mockingDetails(emailService).getInvocations().stream()
                .filter(i -> i.getMethod().getName().equals("sendHtmlEmailReliably"))
                .map(i -> i.getArguments())
                .filter(a -> "order-confirmation".equals(a[0]))
                .map(a -> new Mail((String) a[1], (String) a[2], (String) a[3], (String) a[4], (List<String>) a[5],
                        (Runnable) a[6]))
                .toList();
    }

    private Mail theOrderMail() {
        List<Mail> mails = orderMails();
        assertThat(mails).hasSize(1);
        return mails.get(0);
    }

    private ResponseEntity<Map> post(String method, List<Map<String, Object>> items) {
        Map<String, Object> body = new HashMap<>(Map.of(
                "items", items,
                "shippingAddress", Map.of(
                        "firstName", "John", "lastName", "Doe",
                        "street", "Hauptstrasse", "houseNumber", "1",
                        "city", "Berlin", "postalCode", "10115", "country", "DE"),
                "paymentMethod", method));
        if (method.equals("APPLE_PAY")) body.put("applePayPaymentToken", "{\"paymentData\":{}}");
        return rest.exchange("/orders", HttpMethod.POST, new HttpEntity<>(body, auth(customerToken)), Map.class);
    }

    /** Mollie reports the only order as paid. */
    private void pay() {
        mockPaymentStore.setProviderState(transactionId(), "paid", "creditcard");
        assertThat(webhook(transactionId())).isEqualTo(200);
    }

    private void paidMinutesAgo(int minutes) {
        jdbc.update("UPDATE payments SET paid_at = ?", LocalDateTime.now().minusMinutes(minutes));
    }

    /** An order whose payment row has no id, because Mollie did not answer. */
    private void loseTheAnswer(String method) {
        doThrow(new PaymentException("timeout")).when(paymentProvider).createPayment(any());
        assertThat(post(method, List.of(item(listing, 1))).getStatusCode().value()).isEqualTo(400);
        assertThat(transactionId()).isNull();
    }

    /** Mollie knows the payment tr_1 of the only order and calls it paid. */
    private void mollieSaysPaid() {
        Map<String, Object> order = jdbc.queryForMap("SELECT total, order_number FROM orders");
        doReturn(new PaymentDetails(true, (BigDecimal) order.get("total"), (String) order.get("order_number")))
                .when(paymentProvider).getPaymentDetails("tr_1");
    }

    private int webhook(String paymentId) {
        var headers = new HttpHeaders();
        headers.setContentType(MediaType.APPLICATION_FORM_URLENCODED);
        var form = new LinkedMultiValueMap<String, String>();
        form.add("id", paymentId);
        return rest.exchange("/webhooks/mollie", HttpMethod.POST, new HttpEntity<>(form, headers), Map.class)
                .getStatusCode().value();
    }

    private void shippingProfile(BrandFixture owner, String cost, Integer days) {
        brandShippingProfileRepository.save(BrandShippingProfile.builder().brandPartner(owner.brand())
                .shippingCost(new BigDecimal(cost)).avgShippingDays(days).build());
    }

    private String status() {
        return jdbc.queryForObject("SELECT status FROM orders", String.class);
    }

    private String transactionId() {
        return jdbc.queryForObject("SELECT transaction_id FROM payments", String.class);
    }
}
