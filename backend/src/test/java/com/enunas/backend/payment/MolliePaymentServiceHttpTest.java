package com.enunas.backend.payment;

import com.enunas.backend.exception.PaymentDeclinedException;
import com.enunas.backend.exception.PaymentException;
import com.enunas.backend.exception.PaymentRejectedException;
import com.mollie.mollie.Client;
import com.mollie.mollie.models.components.Security;
import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.springframework.test.util.ReflectionTestUtils;

import java.io.IOException;
import java.math.BigDecimal;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.concurrent.atomic.AtomicInteger;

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
                method, method == CheckoutPaymentMethod.APPLE_PAY ? TOKEN : null));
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
}
