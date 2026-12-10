package com.enunas.backend.brandpartner.integration;

import com.enunas.backend.discount.integration.AbstractDiscountIntegrationTest;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpEntity;
import org.springframework.http.HttpMethod;

import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

class SellerIdentityOptionalIntegrationTest extends AbstractDiscountIntegrationTest {

    @Test
    void flagOff_patchWithoutIdentity_is200() {
        seedBrand("Ident", "ident", "0.18");
        String token = login("ident@it.local", "Brand123!");
        var resp = rest.exchange("/brandpartner/me", HttpMethod.PATCH,
                new HttpEntity<>(Map.of("description", "hi"), auth(token)), Map.class);
        assertThat(resp.getStatusCode().value()).isEqualTo(200);
    }
}
