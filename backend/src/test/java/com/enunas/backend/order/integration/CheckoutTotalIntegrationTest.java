package com.enunas.backend.order.integration;

import com.enunas.backend.discount.integration.AbstractDiscountIntegrationTest;
import com.enunas.backend.payment.PaymentProvider;
import com.enunas.backend.payment.PaymentResult;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpEntity;
import org.springframework.http.HttpMethod;
import org.springframework.http.ResponseEntity;
import org.springframework.test.context.bean.override.mockito.MockitoBean;

import java.math.BigDecimal;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/** The customer pays the total the checkout showed, or is told that it changed. */
@SuppressWarnings("rawtypes")
class CheckoutTotalIntegrationTest extends AbstractDiscountIntegrationTest {

    @MockitoBean private PaymentProvider paymentProvider;

    private String customer;
    private long listing;

    /** 100.00, with the code TEN 90.00, plus the default shipping. */
    @BeforeEach
    void seedCart() {
        seedAdmin();
        assertThat(createAdminDiscount(login("admin@it.local", "Admin123!"), Map.of("code", "TEN", "percent", 0.10))
                .getStatusCode().value()).isEqualTo(201);
        BrandFixture brand = seedBrand("Alpha", "alpha", "0.15");
        listing = seedListing(brand.brand(), brand.user(), "100.00", 5);
        seedCustomer();
        customer = login("customer@it.local", "Customer123!");
        when(paymentProvider.createPayment(any())).thenReturn(new PaymentResult("tr_1", "https://pay.example/x"));
    }

    @Test
    void priceChanged_isRefused_andNothingIsKept() {
        BigDecimal seen = quotedTotal();
        priceNow("105.00");

        assertRefused(send("/orders", Map.of("expectedTotal", seen)));
    }

    /** Apple Pay charges the card during the request, so there is no payment page to notice it on. */
    @Test
    void applePay_priceChanged_isNotCharged() {
        BigDecimal seen = quotedTotal();
        priceNow("105.00");

        assertRefused(send("/orders", Map.of("expectedTotal", seen,
                "paymentMethod", "APPLE_PAY", "applePayPaymentToken", "{\"paymentData\":{}}")));
    }

    @Test
    void sameTotal_inAnotherScale_isAccepted() {
        ResponseEntity<Map> resp = send("/orders", Map.of("expectedTotal", quotedTotal().setScale(3)));

        assertThat(resp.getStatusCode().value()).as("%s", resp.getBody()).isEqualTo(201);
    }

    /** The website that is live does not send the field yet. */
    @Test
    void withoutTotal_worksAsBefore() {
        priceNow("105.00");

        assertThat(send("/orders", Map.of()).getStatusCode().value()).isEqualTo(201);
    }

    /** The preview is where the customer learns the new total. */
    @Test
    void preview_ignoresIt() {
        ResponseEntity<Map> resp = send("/orders/preview", Map.of("expectedTotal", "1.00"));

        assertThat(resp.getStatusCode().value()).as("%s", resp.getBody()).isEqualTo(200);
    }

    private void assertRefused(ResponseEntity<Map> resp) {
        assertThat(resp.getStatusCode().value()).as("%s", resp.getBody()).isEqualTo(409);
        assertThat(resp.getBody().get("code")).isEqualTo("TOTAL_CHANGED");
        assertThat(resp.getBody().get("message"))
                .isEqualTo("Der Preis hat sich geändert. Bitte prüfe den neuen Gesamtbetrag.");
        assertThat(jdbc.queryForObject("SELECT count(*) FROM orders", Long.class)).isZero();
        assertThat(jdbc.queryForObject("SELECT stock_quantity FROM product_variants", Integer.class)).isEqualTo(5);
        assertThat(usedCount("TEN")).isZero();
        verify(paymentProvider, never()).createPayment(any());
    }

    private BigDecimal quotedTotal() {
        return new BigDecimal(send("/orders/preview", Map.of()).getBody().get("total").toString());
    }

    private void priceNow(String gross) {
        jdbc.update("UPDATE listings SET price = ? WHERE id = ?", new BigDecimal(gross), listing);
    }

    private ResponseEntity<Map> send(String path, Map<String, Object> extra) {
        Map<String, Object> body = new HashMap<>(extra);
        body.put("items", List.of(item(listing, 1)));
        body.put("discountCode", "TEN");
        body.put("shippingAddress", Map.of("firstName", "John", "lastName", "Doe", "street", "Hauptstrasse",
                "houseNumber", "1", "city", "Berlin", "postalCode", "10115", "country", "DE"));
        return rest.exchange(path, HttpMethod.POST, new HttpEntity<>(body, auth(customer)), Map.class);
    }
}
