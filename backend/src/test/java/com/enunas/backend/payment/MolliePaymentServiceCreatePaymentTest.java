package com.enunas.backend.payment;

import org.junit.jupiter.params.provider.ValueSource;
import org.junit.jupiter.params.ParameterizedTest;
import com.enunas.backend.exception.PaymentDeclinedException;
import com.enunas.backend.exception.PaymentException;
import com.enunas.backend.exception.PaymentRejectedException;
import com.enunas.backend.exception.PaymentRetryLaterException;
import com.mollie.mollie.Client;
import com.mollie.mollie.models.components.Method;
import com.mollie.mollie.models.components.PaymentRequest;
import com.mollie.mollie.models.components.PaymentResponse;
import com.mollie.mollie.models.components.PaymentResponseStatus;
import com.mollie.mollie.models.components.Url;
import com.mollie.mollie.models.errors.ClientError;
import com.mollie.mollie.models.operations.CreatePaymentRequestBuilder;
import com.mollie.mollie.models.operations.CreatePaymentResponse;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.test.util.ReflectionTestUtils;

import java.math.BigDecimal;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.RETURNS_DEEP_STUBS;
import static org.mockito.Mockito.RETURNS_SELF;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.atLeastOnce;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class MolliePaymentServiceCreatePaymentTest {

    private static final String DECLINE_TEXT =
            "Apple Pay payment was declined. Please try again or choose another payment method.";

    private final Client client = mock(Client.class, RETURNS_DEEP_STUBS);
    private final CreatePaymentRequestBuilder call = mock(CreatePaymentRequestBuilder.class, RETURNS_SELF);
    private final MolliePaymentService service = new MolliePaymentService(client);

    MolliePaymentServiceCreatePaymentTest() {
        ReflectionTestUtils.setField(service, "webhookUrl", "https://hook");
        when(client.payments().create().paymentRequest(any(PaymentRequest.class))).thenReturn(call);
    }

    private CreatePaymentCommand command(CheckoutPaymentMethod method, String token) {
        return new CreatePaymentCommand(new BigDecimal("10.00"), "EUR", "d", "http://r", method, token, "ENS-X");
    }

    private void mollieAnswers(PaymentResponseStatus status, String checkoutHref) throws Exception {
        PaymentResponse payment = mock(PaymentResponse.class, RETURNS_DEEP_STUBS);
        when(payment.id()).thenReturn("tr_1");
        when(payment.status()).thenReturn(status);
        Url url = mock(Url.class);
        when(url.href()).thenReturn(checkoutHref);
        when(payment.links().checkout()).thenReturn(checkoutHref == null ? Optional.empty() : Optional.of(url));
        CreatePaymentResponse response = mock(CreatePaymentResponse.class);
        when(response.paymentResponse()).thenReturn(Optional.of(payment));
        when(call.call()).thenReturn(response);
    }

    private void mollieThrows(int code) throws Exception {
        ClientError error = mock(ClientError.class);
        when(error.code()).thenReturn(code);
        when(error.getMessage()).thenReturn("nope");
        when(call.call()).thenThrow(error);
    }

    private PaymentRequest sent() {
        ArgumentCaptor<PaymentRequest> captor = ArgumentCaptor.forClass(PaymentRequest.class);
        verify(client.payments().create(), atLeastOnce()).paymentRequest(captor.capture());
        return captor.getAllValues().getLast();
    }

    @Test
    void applePay_setsMethodAndToken_andAllowsMissingCheckoutLink() throws Exception {
        mollieAnswers(PaymentResponseStatus.PAID, null);

        PaymentResult result = service.createPayment(command(CheckoutPaymentMethod.APPLE_PAY, "tok"));

        assertThat(result).isEqualTo(new PaymentResult("tr_1", null));
        PaymentRequest request = sent();
        assertThat(request.method().get().value()).isEqualTo(Method.APPLEPAY);
        assertThat(request.applePayPaymentToken()).contains("tok");
    }

    @Test
    void applePay_failedStatus_throwsDeclined() throws Exception {
        mollieAnswers(PaymentResponseStatus.FAILED, null);
        assertThatThrownBy(() -> service.createPayment(command(CheckoutPaymentMethod.APPLE_PAY, "tok")))
                .isInstanceOf(PaymentDeclinedException.class)
                .hasMessage(DECLINE_TEXT);
    }

    @Test
    void applePay_422_throwsDeclined_withFixedMessage() throws Exception {
        mollieThrows(422);
        assertThatThrownBy(() -> service.createPayment(command(CheckoutPaymentMethod.APPLE_PAY, "tok")))
                .isInstanceOf(PaymentDeclinedException.class)
                .hasMessage(DECLINE_TEXT)
                .hasCauseInstanceOf(ClientError.class);
    }

    @Test
    void applePay_401_isRejectedButNotDeclined() throws Exception {
        mollieThrows(401);
        assertThatThrownBy(() -> service.createPayment(command(CheckoutPaymentMethod.APPLE_PAY, "tok")))
                .isInstanceOf(PaymentRejectedException.class)
                .isNotInstanceOf(PaymentDeclinedException.class);
    }

    @Test
    void applePay_429_isRetryLaterNotDeclined() throws Exception {
        mollieThrows(429);
        assertThatThrownBy(() -> service.createPayment(command(CheckoutPaymentMethod.APPLE_PAY, "tok")))
                .isInstanceOf(PaymentRetryLaterException.class)
                .isNotInstanceOf(PaymentDeclinedException.class);
    }

    @Test
    void applePay_5xx_isAmbiguous() throws Exception {
        mollieThrows(503);
        assertThatThrownBy(() -> service.createPayment(command(CheckoutPaymentMethod.APPLE_PAY, "tok")))
                .isInstanceOf(PaymentException.class)
                .isNotInstanceOf(PaymentRejectedException.class);
    }

    @Test
    void paypal_setsMethod_andReturnsCheckoutLink() throws Exception {
        mollieAnswers(PaymentResponseStatus.OPEN, "https://pay/x");

        PaymentResult result = service.createPayment(command(CheckoutPaymentMethod.PAYPAL, null));

        assertThat(result.checkoutUrl()).isEqualTo("https://pay/x");
        assertThat(sent().method().get().value()).isEqualTo(Method.PAYPAL);
    }

    @Test
    void hosted_sendsNoMethod_andReturnsCheckoutLink() throws Exception {
        mollieAnswers(PaymentResponseStatus.OPEN, "https://pay/x");

        PaymentResult result = service.createPayment(command(CheckoutPaymentMethod.HOSTED, null));

        assertThat(result.checkoutUrl()).isEqualTo("https://pay/x");
        assertThat(sent().method().isPresent()).isFalse();
    }

    @Test
    void hosted_4xx_isNotDeclined() throws Exception {
        mollieThrows(422);
        assertThatThrownBy(() -> service.createPayment(command(CheckoutPaymentMethod.HOSTED, null)))
                .isInstanceOf(PaymentException.class)
                .isNotInstanceOf(PaymentDeclinedException.class);
    }

    @ParameterizedTest
    @ValueSource(strings = {"canceled", "expired"})
    void applePay_canceledOrExpired_throwsDeclined(String status) throws Exception {
        mollieAnswers(PaymentResponseStatus.of(status), null);
        assertThatThrownBy(() -> service.createPayment(command(CheckoutPaymentMethod.APPLE_PAY, "tok")))
                .isInstanceOf(PaymentDeclinedException.class);
    }

    @ParameterizedTest
    @ValueSource(strings = {"open", "pending", "authorized", "paid"})
    void applePay_otherStatuses_areNotDeclined(String status) throws Exception {
        mollieAnswers(PaymentResponseStatus.of(status), null);
        assertThat(service.createPayment(command(CheckoutPaymentMethod.APPLE_PAY, "tok")).paymentId()).isEqualTo("tr_1");
    }
}
