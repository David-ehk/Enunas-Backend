package com.enunas.backend.payment;

import com.enunas.backend.discount.integration.AbstractDiscountIntegrationTest;
import com.enunas.backend.exception.PaymentRejectedException;
import com.enunas.backend.exception.PaymentRetryLaterException;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpEntity;
import org.springframework.http.HttpMethod;
import org.springframework.http.ResponseEntity;
import org.springframework.test.context.bean.override.mockito.MockitoBean;

import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

class ApplePaySessionControllerTest extends AbstractDiscountIntegrationTest {

    @MockitoBean private PaymentProvider paymentProvider;

    private static final String URL = "/checkout/apple-pay/session";

    @SuppressWarnings("rawtypes")
    private ResponseEntity<Map> post(String token, String validationUrl) {
        return rest.exchange(URL, HttpMethod.POST,
                new HttpEntity<>(Map.of("validationUrl", validationUrl), token == null ? null : auth(token)), Map.class);
    }

    @SuppressWarnings("rawtypes")
    @Test
    void validAppleUrl_returnsProviderSession() {
        seedCustomer();
        String apple = "https://apple-pay-gateway.apple.com/paymentservices/startSession";
        when(paymentProvider.requestApplePaySession(apple)).thenReturn(Map.of("merchantIdentifier", "m1"));

        ResponseEntity<Map> resp = post(login("customer@it.local", "Customer123!"), apple);

        assertThat(resp.getStatusCode().value()).isEqualTo(200);
        assertThat(resp.getBody()).isEqualTo(Map.of("merchantIdentifier", "m1"));
    }

    @Test
    void nonAppleUrls_areRejected_withoutCallingProvider() {
        seedCustomer();
        String token = login("customer@it.local", "Customer123!");
        for (String bad : new String[] {"https://evil.com/apple.com", "http://apple-pay-gateway.apple.com/x",
                "https://apple.com.evil.com/x", "not a url"}) {
            assertThat(post(token, bad).getStatusCode().value()).as(bad).isEqualTo(400);
        }
        verifyNoInteractions(paymentProvider);
    }

    @SuppressWarnings("rawtypes")
    @Test
    void providerFailure_hidesProviderText() {
        seedCustomer();
        String apple = "https://apple-pay-gateway.apple.com/x";
        when(paymentProvider.requestApplePaySession(apple)).thenThrow(
                new PaymentRejectedException("Mollie rejected requestApplePaySession (HTTP 422): secret detail", null));

        ResponseEntity<Map> resp = post(login("customer@it.local", "Customer123!"), apple);

        assertThat(resp.getStatusCode().value()).isEqualTo(400);
        assertThat(resp.getBody().get("message"))
                .isEqualTo("Apple Pay is currently unavailable. Please choose another payment method.");
    }

    @SuppressWarnings("rawtypes")
    @Test
    void providerThrottled_staysRetryable_andHidesProviderText() {
        seedCustomer();
        String apple = "https://apple-pay-gateway.apple.com/x";
        when(paymentProvider.requestApplePaySession(apple)).thenThrow(
                new PaymentRetryLaterException("Mollie rejected requestApplePaySession (HTTP 429): secret detail", null));

        ResponseEntity<Map> resp = post(login("customer@it.local", "Customer123!"), apple);

        assertThat(resp.getStatusCode().value()).isEqualTo(503);
        assertThat(resp.getBody().toString()).doesNotContain("secret detail");
    }

    @Test
    void anonymous_isUnauthorized() {
        assertThat(post(null, "https://apple-pay-gateway.apple.com/x").getStatusCode().value()).isEqualTo(401);
    }
}
