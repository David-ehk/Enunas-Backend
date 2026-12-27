package com.enunas.backend.payment;

import com.enunas.backend.exception.PaymentDeclinedException;
import com.enunas.backend.exception.PaymentException;
import com.enunas.backend.exception.PaymentRejectedException;
import com.enunas.backend.exception.PaymentRetryLaterException;
import com.mollie.mollie.Client;
import com.mollie.mollie.models.components.Security;
import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.springframework.test.util.ReflectionTestUtils;

import java.io.IOException;
import java.math.BigDecimal;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/** The real Mollie SDK against a local stub: covers its retries and error bodies, which a mocked client hides. */
@ExtendWith(OutputCaptureExtension.class)
class MolliePaymentServiceHttpTest {

    /** Stub answer: close the connection without one. */
    private static final int DROP = 0;

    private static final String SECRET = "MIAGCSqGSIb3DQEHAqCAMIACAQExDTALBglghkgBZQMEAgEw+gAYJKoZIhvcNAQcBAACggDCC";
    private static final String TOKEN = "{\"paymentData\":{\"data\":\"" + SECRET + "\"}}";

    private final HttpServer server = HttpServer.create(new InetSocketAddress(InetAddress.getLoopbackAddress(), 0), 0);
    private final AtomicInteger requests = new AtomicInteger();
    private final MolliePaymentService service;

    MolliePaymentServiceHttpTest() throws IOException {
        server.start();
        service = new MolliePaymentService(Client.builder()
                .serverURL("http://127.0.0.1:" + server.getAddress().getPort())
                .security(Security.builder().apiKey("test_stub").build())
                .build());
        ReflectionTestUtils.setField(service, "webhookUrl", "https://hook");
    }

    @AfterEach
    void stop() {
        server.stop(0);
    }

    /** Answers the n-th request with the n-th status (the last one repeats), always with this detail. */
    private void mollieAnswers(String detail, int... statuses) {
        server.createContext("/", exchange -> {
            exchange.getRequestBody().readAllBytes();
            int status = statuses[Math.min(requests.getAndIncrement(), statuses.length - 1)];
            if (status != DROP) {
                // The SDK drops the body of an error it cannot parse, and _links is mandatory there.
                byte[] body = ("{\"status\":" + status + ",\"title\":\"T\",\"detail\":\"" + detail + "\",\"_links\":"
                        + "{\"documentation\":{\"href\":\"https://docs.mollie.com/errors\",\"type\":\"text/html\"}}}")
                        .getBytes(StandardCharsets.UTF_8);
                exchange.getResponseHeaders().set("Content-Type", "application/hal+json");
                exchange.sendResponseHeaders(status, body.length);
                exchange.getResponseBody().write(body);
            }
            exchange.close();
        });
    }

    private void pay(CheckoutPaymentMethod method) {
        service.createPayment(new CreatePaymentCommand(new BigDecimal("10.00"), "EUR", "Enunas order X", "https://r",
                method, method == CheckoutPaymentMethod.APPLE_PAY ? TOKEN : null, "ENS-X"));
    }

    /** Answers with one payment; returns the body of the last request. */
    private AtomicReference<String> mollieReturnsPayment(int status, String metadata) {
        return mollieReturnsPayment(status, "paid", metadata);
    }

    private AtomicReference<String> mollieReturnsPayment(int status, String paymentStatus, String metadata) {
        var requestBody = new AtomicReference<String>();
        server.createContext("/", exchange -> {
            requestBody.set(new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8));
            byte[] body = ("{\"resource\":\"payment\",\"id\":\"tr_1\",\"mode\":\"test\",\"status\":\"" + paymentStatus + "\","
                    + "\"createdAt\":\"2026-12-20T10:00:00+00:00\",\"description\":\"d\",\"profileId\":\"pfl_1\","
                    + "\"sequenceType\":\"oneoff\",\"amount\":{\"currency\":\"EUR\",\"value\":\"10.00\"},"
                    + metadata
                    + "\"_links\":{\"self\":{\"href\":\"https://x\",\"type\":\"application/hal+json\"},"
                    + "\"checkout\":{\"href\":\"https://pay\",\"type\":\"text/html\"},"
                    + "\"dashboard\":{\"href\":\"https://d\",\"type\":\"text/html\"},"
                    + "\"documentation\":{\"href\":\"https://x\",\"type\":\"text/html\"}}}")
                    .getBytes(StandardCharsets.UTF_8);
            exchange.getResponseHeaders().set("Content-Type", "application/hal+json");
            exchange.sendResponseHeaders(status, body.length);
            exchange.getResponseBody().write(body);
            exchange.close();
        });
        return requestBody;
    }

    @Test
    void createPayment_sendsOrderNumberAsMetadata() {
        var requestBody = mollieReturnsPayment(201, "");

        pay(CheckoutPaymentMethod.HOSTED);

        assertThat(requestBody.get()).contains("\"metadata\":{\"orderNumber\":\"ENS-X\"}");
    }

    @Test
    void getPaymentDetails_readsOrderNumber() {
        mollieReturnsPayment(200, "\"metadata\":{\"orderNumber\":\"ENS-X\"},");

        assertThat(service.getPaymentDetails("tr_1"))
                .isEqualTo(new PaymentDetails(true, new BigDecimal("10.00"), "ENS-X"));
    }

    @ParameterizedTest
    @ValueSource(strings = {"", "\"metadata\":null,", "\"metadata\":\"ENS-X\",", "\"metadata\":{\"other\":\"ENS-X\"},"})
    void getPaymentDetails_withoutOrStrangeMetadata_hasNullOrderNumber(String metadata) {
        mollieReturnsPayment(200, metadata);

        assertThat(service.getPaymentDetails("tr_1").orderNumber()).isNull();
    }

    @ParameterizedTest
    @ValueSource(strings = {"open", "pending"})
    void getPaymentDetails_readsStatusAndMethodOfAWaitingTransfer(String status) {
        mollieReturnsPayment(200, status, "\"method\":\"banktransfer\",");

        PaymentDetails details = service.getPaymentDetails("tr_1");

        assertThat(details.status()).isEqualTo(status);
        assertThat(details.method()).isEqualTo("banktransfer");
        assertThat(details.awaitsBankTransfer()).isTrue();
        assertThat(details.hasEnded()).isFalse();
    }

    /** Mollie reports Apple Pay as a card payment with a wallet. */
    @Test
    void getPaymentDetails_cardThroughApplePay_isApplePay() {
        mollieReturnsPayment(200, "\"method\":\"creditcard\",\"details\":{\"wallet\":\"applepay\"},");

        assertThat(service.getPaymentDetails("tr_1").method()).isEqualTo("applepay");
    }

    @Test
    void getPaymentDetails_cardWithoutAWallet_isACard() {
        mollieReturnsPayment(200, "\"method\":\"creditcard\",\"details\":{\"cardLabel\":\"Visa\"},");

        assertThat(service.getPaymentDetails("tr_1").method()).isEqualTo("creditcard");
    }

    @ParameterizedTest
    @ValueSource(strings = {"canceled", "expired", "failed"})
    void getPaymentDetails_definitiveStatus_hasEnded(String status) {
        mollieReturnsPayment(200, status, "\"method\":\"banktransfer\",");

        PaymentDetails details = service.getPaymentDetails("tr_1");

        assertThat(details.hasEnded()).isTrue();
        assertThat(details.awaitsBankTransfer()).isFalse();
    }

    @ParameterizedTest
    @ValueSource(strings = {"", "\"method\":null,"})
    void getPaymentDetails_openWithoutAMethod_isNeitherEndedNorAWaitingTransfer(String method) {
        mollieReturnsPayment(200, "open", method);

        PaymentDetails details = service.getPaymentDetails("tr_1");

        assertThat(details.method()).isNull();
        assertThat(details.hasEnded()).isFalse();
        assertThat(details.awaitsBankTransfer()).isFalse();
    }

    /** The 503 attempt may have charged the card: a retry's 422 must not turn that into "declined". */
    @Test
    void applePay_5xx_isNotRetried_andStaysAmbiguous() {
        mollieAnswers("x", 503, 422);

        assertThatThrownBy(() -> pay(CheckoutPaymentMethod.APPLE_PAY))
                .isInstanceOf(PaymentException.class)
                .isNotInstanceOf(PaymentRejectedException.class);
        assertThat(requests).hasValue(1);
    }

    @Test
    void applePay_droppedConnection_isNotRetried_andStaysAmbiguous() {
        mollieAnswers("x", DROP, 422);

        assertThatThrownBy(() -> pay(CheckoutPaymentMethod.APPLE_PAY))
                .isInstanceOf(PaymentException.class)
                .isNotInstanceOf(PaymentRejectedException.class);
        assertThat(requests).hasValue(1);
    }

    /** The 502 attempt may have refunded: a retry's 409 must not turn that into "nothing was refunded". */
    @Test
    void refund_5xx_isNotRetried_andStaysAmbiguous() {
        mollieAnswers("x", 502, 409);

        assertThatThrownBy(() -> service.refundPayment(new RefundCommand("tr_1", new BigDecimal("50.00"), "r", "key-1")))
                .isInstanceOf(PaymentException.class)
                .isNotInstanceOf(PaymentRejectedException.class);
        assertThat(requests).hasValue(1);
    }

    @Test
    void hosted_5xx_isStillRetried() {
        mollieAnswers("x", 503, 422);

        assertThatThrownBy(() -> pay(CheckoutPaymentMethod.HOSTED)).isInstanceOf(PaymentRejectedException.class);
        assertThat(requests).hasValue(2);
    }

    @Test
    void applePayDecline_logsMolliesReason_butNotToTheCustomer(CapturedOutput output) {
        mollieAnswers("REASON-DETAIL", 422);

        assertThatThrownBy(() -> pay(CheckoutPaymentMethod.APPLE_PAY))
                .isInstanceOf(PaymentDeclinedException.class)
                .hasMessage(PaymentDeclinedException.CUSTOMER_MESSAGE);
        assertThat(output).contains("Enunas order X").contains("REASON-DETAIL");
    }

    @Test
    void other4xx_logsMolliesReason_butKeepsItOutOfTheMessage(CapturedOutput output) {
        mollieAnswers("REASON-DETAIL", 401);

        assertThatThrownBy(() -> pay(CheckoutPaymentMethod.APPLE_PAY))
                .isInstanceOf(PaymentRejectedException.class)
                .hasMessage("Mollie rejected createPayment (HTTP 401): API error occurred");
        assertThat(output).contains("REASON-DETAIL");
    }

    @Test
    void echoedApplePayToken_isRedactedInTheLog(CapturedOutput output) {
        mollieAnswers("REASON-DETAIL " + TOKEN.replace("\"", "\\\""), 422);

        assertThatThrownBy(() -> pay(CheckoutPaymentMethod.APPLE_PAY)).isInstanceOf(PaymentDeclinedException.class);
        assertThat(output).contains("REASON-DETAIL").contains("[redacted]").doesNotContain(SECRET);
    }

    /** One refund with this metadata and no chargebacks. */
    private void mollieListsRefund(String metadata) {
        server.createContext("/", exchange -> {
            boolean refunds = exchange.getRequestURI().getPath().endsWith("/refunds");
            String refund = "{\"resource\":\"refund\",\"id\":\"re_1\",\"mode\":\"test\",\"description\":\"d\","
                    + "\"amount\":{\"currency\":\"EUR\",\"value\":\"50.00\"},\"status\":\"refunded\"," + metadata
                    + "\"createdAt\":\"2026-12-20T10:00:00+00:00\",\"paymentId\":\"tr_1\",\"_links\":{"
                    + "\"self\":{\"href\":\"https://x\",\"type\":\"application/hal+json\"},"
                    + "\"payment\":{\"href\":\"https://x\",\"type\":\"application/hal+json\"}}}";
            byte[] body = ("{\"count\":" + (refunds ? 1 : 0) + ",\"_embedded\":{"
                    + (refunds ? "\"refunds\":[" + refund + "]" : "\"chargebacks\":[]") + "},\"_links\":{"
                    + "\"self\":{\"href\":\"https://x\",\"type\":\"application/hal+json\"},\"previous\":null,\"next\":null,"
                    + "\"documentation\":{\"href\":\"https://x\",\"type\":\"text/html\"}}}")
                    .getBytes(StandardCharsets.UTF_8);
            exchange.getResponseHeaders().set("Content-Type", "application/hal+json");
            exchange.sendResponseHeaders(200, body.length);
            exchange.getResponseBody().write(body);
            exchange.close();
        });
    }

    @Test
    void listReversals_readsTheClaimKey() {
        mollieListsRefund("\"metadata\":{\"claimKey\":\"key-1\"},");

        assertThat(service.listReversals("tr_1")).containsExactly(new ProviderReversal(
                ProviderReversal.Type.REFUND, "re_1", new BigDecimal("50.00"), "key-1"));
    }

    @ParameterizedTest
    @ValueSource(strings = {"", "\"metadata\":null,", "\"metadata\":\"key-1\",", "\"metadata\":{\"other\":\"key-1\"},"})
    void listReversals_withoutOrStrangeMetadata_hasNoClaimKey(String metadata) {
        mollieListsRefund(metadata);

        assertThat(service.listReversals("tr_1")).containsExactly(new ProviderReversal(
                ProviderReversal.Type.REFUND, "re_1", new BigDecimal("50.00")));
    }

    @Test
    void listReversals_throttled_isRetryLater() {
        mollieAnswers("x", 429);

        assertThatThrownBy(() -> service.listReversals("tr_1")).isInstanceOf(PaymentRetryLaterException.class);
    }
}
