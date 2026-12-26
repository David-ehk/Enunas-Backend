package com.enunas.backend.order.integration;

import com.enunas.backend.brandpartner.brandshippingprofile.BrandShippingProfile;
import com.enunas.backend.brandpartner.brandshippingprofile.BrandShippingProfileRepository;
import com.enunas.backend.discount.integration.AbstractDiscountIntegrationTest;
import com.enunas.backend.exception.PaymentDeclinedException;
import com.enunas.backend.exception.PaymentException;
import com.enunas.backend.order.OrderConfirmationMail;
import com.enunas.backend.payment.PaymentDetails;
import com.enunas.backend.payment.PaymentProvider;
import com.enunas.backend.payment.PaymentResult;
import com.enunas.backend.payment.RefundResult;
import com.enunas.backend.user.EmailService;
import com.enunas.backend.user.EmailTemplates;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.springframework.http.HttpEntity;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpMethod;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean;
import org.springframework.util.LinkedMultiValueMap;
import org.springframework.web.util.HtmlUtils;

import java.io.IOException;
import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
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
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.mockingDetails;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;

/**
 * The mail that accepts the order goes out once, as soon as the payment is linked to the order, and
 * carries what § 312f BGB asks for. Run with {@code -DemailPreviewDir=<dir>} to get its HTML.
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

    @ParameterizedTest
    @CsvSource({"HOSTED,Auswahl auf der Zahlungsseite", "PAYPAL,PayPal", "APPLE_PAY,Apple Pay"})
    void everyMethod_getsOneMailAtOnce(String method, String label) {
        ResponseEntity<Map> order = post(method, List.of(item(listing, 1)));

        assertThat(order.getStatusCode().value()).isEqualTo(201);
        String number = (String) order.getBody().get("orderNumber");
        Mail mail = theOrderMail();
        assertThat(mail.reference()).isEqualTo(number);
        assertThat(mail.to()).isEqualTo("customer@it.local");
        assertThat(mail.subject()).isEqualTo("Bestellbestätigung " + number);
        assertThat(mail.attachments()).containsExactly("AGB-Enunas.pdf", "Widerrufsbelehrung-Enunas.pdf");
        assertThat(mail.text()).contains("Wir nehmen deine Bestellung " + number + " " + ACCEPTED, "123,99 €",
                "Zahlungsart", ">" + label + "<");

        String paymentId = transactionId();
        mockPaymentStore.setProviderState(paymentId, "paid", null);
        assertThat(webhook(paymentId)).isEqualTo(200);
        assertThat(webhook(paymentId)).isEqualTo(200);

        assertThat(status()).isEqualTo("PAID");
        assertThat(orderMails()).hasSize(1);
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
    void paymentFails_nothingUntrueWasSaid() {
        post("HOSTED", List.of(item(listing, 1)));
        mockPaymentStore.setProviderState(transactionId(), "expired", null);

        assertThat(webhook(transactionId())).isEqualTo(200);

        assertThat(status()).isEqualTo("CANCELLED");
        var inOrder = inOrder(emailService);
        inOrder.verify(emailService).sendHtmlEmailReliably(eq("order-confirmation"), any(), any(), any(), any(), any());
        inOrder.verify(emailService).sendHtmlEmail(eq("customer@it.local"), contains("ist abgelaufen"), anyString());
        assertThat(theOrderMail().text()).contains("Kommt die Zahlung nicht zustande")
                .doesNotContain("ist bestätigt.", "bereitet deine Artikel jetzt");
    }

    @Test
    void buildFails_theOrderStillSucceeds(CapturedOutput log) {
        doThrow(new IllegalStateException("broken")).when(templates).render(eq("order-confirmation"), any());

        assertThat(post("HOSTED", List.of(item(listing, 1))).getStatusCode().value()).isEqualTo(201);

        assertThat(transactionId()).isNotNull();
        assertThat(orderMails()).isEmpty();
        assertThat(log).contains(MARKER);
    }

    @Test
    void buildFailsInTheWebhook_theOrderIsStillPaid(CapturedOutput log) {
        loseTheAnswer("APPLE_PAY");
        mollieSaysPaid();
        doThrow(new IllegalStateException("broken")).when(templates).render(eq("order-confirmation"), any());

        assertThat(webhook("tr_1")).isEqualTo(200);

        assertThat(status()).isEqualTo("PAID");
        assertThat(log).contains(MARKER);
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
        clearInvocations(emailService);
        // Stored in UTC; in Berlin this is already the 20th.
        jdbc.update("UPDATE orders SET created_at = TIMESTAMP '2026-12-19 23:30:00' WHERE id = ?", id);
        jdbc.update("UPDATE order_items SET variant_snapshot_image_key = 'products/1.jpg' WHERE order_id = ?", id);

        orderConfirmationMail.send(id);

        assertThat(theOrderMail().text()).contains("20. Dezember 2026",
                "<img src=\"http://localhost:1/cdn/products/1.jpg\"");
    }

    @Test
    void containsSellerAndWarranty() {
        shippingProfile(brand, "4.99", 1);

        post("HOSTED", List.of(item(listing, 1)));

        assertThat(theOrderMail().text()).contains("Lieferzeit: höchstens 1 Werktag<",
                "David Emmanuel Hod Konan<br>Einzelunternehmen „Enunas“<br>Appenzellerstr. 113<br>81475 München",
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
        clearInvocations(emailService);
        jdbc.update("UPDATE order_items SET variant_snapshot_image_key = 'products/1.jpg' WHERE order_id = ?", id);

        orderConfirmationMail.send(id);

        String html = theOrderMail().html();
        assertThat(html.getBytes(StandardCharsets.UTF_8).length).isLessThan(100 * 1024);
        String previewDir = System.getProperty("emailPreviewDir");
        if (previewDir != null) {
            Files.createDirectories(Path.of(previewDir));
            Files.writeString(Path.of(previewDir, "order-confirmation-real.html"), html);
        }
    }

    // ===== helpers =====

    private record Mail(String reference, String to, String subject, String html, List<String> attachments) {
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
                .map(a -> new Mail((String) a[1], (String) a[2], (String) a[3], (String) a[4], (List<String>) a[5]))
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
