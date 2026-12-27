package com.enunas.backend.upsell;

import com.enunas.backend.discount.integration.AbstractDiscountIntegrationTest;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpEntity;
import org.springframework.http.HttpMethod;
import org.springframework.http.ResponseEntity;

import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

/** A fresh database: the admin has never touched the switch. */
@SuppressWarnings("rawtypes")
class UpsellOfferDisabledIntegrationTest extends AbstractDiscountIntegrationTest {

    @Test
    void featureOff_neverOffers_nothingPersisted() {
        seedCustomer();
        BrandFixture b = seedBrand("BrandA", "brand-a", "0.25");
        long bought = seedListing(b.brand(), b.user(), "100.00", 10);
        seedListing(b.brand(), b.user(), "50.00", 10);
        String token = login("customer@it.local", "Customer123!");
        ResponseEntity<Map> created = postOrder(token, null, List.of(item(bought, 1)));
        confirmPaid(orderId(created));

        ResponseEntity<Map> resp = rest.exchange("/orders/" + created.getBody().get("orderNumber") + "/upsell-offer",
                HttpMethod.POST, new HttpEntity<>(auth(token)), Map.class);

        assertThat(resp.getStatusCode().value()).isEqualTo(200);
        assertThat(resp.getBody().get("eligible")).isEqualTo(false);
        assertThat(jdbc.queryForObject("SELECT count(*) FROM upsell_offer", Long.class)).isZero();
    }
}
