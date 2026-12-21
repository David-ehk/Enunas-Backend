package com.enunas.backend.payment.mock;

import com.enunas.backend.exception.PaymentDeclinedException;
import com.enunas.backend.payment.CheckoutPaymentMethod;
import com.enunas.backend.payment.CreatePaymentCommand;
import com.enunas.backend.payment.PaymentResult;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;

class MockApplePayTest {

    private final MockPaymentStore store = mock(MockPaymentStore.class);
    private final MockWebhookDispatcher dispatcher = mock(MockWebhookDispatcher.class);
    private final MockPaymentService service = new MockPaymentService(store, dispatcher);

    private CreatePaymentCommand applePay(String token) {
        return new CreatePaymentCommand(new BigDecimal("10.00"), "EUR", "d", "http://r",
                CheckoutPaymentMethod.APPLE_PAY, token, "ENS-X");
    }

    @Test
    void anyToken_paysWithoutCheckoutUrl() {
        PaymentResult result = service.createPayment(applePay("ok"));

        assertThat(result.checkoutUrl()).isNull();
        verify(store).save(any());
        verify(dispatcher).dispatchPaymentPaid(result.paymentId());
    }

    @Test
    void declineToken_throwsBeforeAnythingIsStored() {
        assertThatThrownBy(() -> service.createPayment(applePay("decline")))
                .isInstanceOf(PaymentDeclinedException.class)
                .hasMessage("Apple Pay payment was declined. Please try again or choose another payment method.");
        verify(store, never()).save(any());
        verify(dispatcher, never()).dispatchPaymentPaid(any());
    }
}
