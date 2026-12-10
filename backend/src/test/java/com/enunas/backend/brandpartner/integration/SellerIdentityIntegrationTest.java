package com.enunas.backend.brandpartner.integration;

import com.enunas.backend.discount.integration.AbstractDiscountIntegrationTest;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpEntity;
import org.springframework.http.HttpMethod;
import org.springframework.test.context.TestPropertySource;

import java.util.HashMap;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

@TestPropertySource(properties = "app.tax.seller-identity-required=true")
class SellerIdentityIntegrationTest extends AbstractDiscountIntegrationTest {

    @SuppressWarnings("rawtypes")
    private org.springframework.http.ResponseEntity<Map> patch(Map<String, Object> body) {
        seedBrand("Ident", "ident", "0.18");
        String token = login("ident@it.local", "Brand123!");
        return rest.exchange("/brandpartner/me", HttpMethod.PATCH, new HttpEntity<>(body, auth(token)), Map.class);
    }

    @Test
    void flagOn_missingIdentity_is400NamingMissingFields() {
        var resp = patch(Map.of("description", "hi"));
        assertThat(resp.getStatusCode().value()).isEqualTo(400);
        assertThat((String) resp.getBody().get("message"))
                .contains("sellerType", "legalName", "taxIdentificationNumber");
    }

    @Test
    void flagOn_completeIndividual_is200() {
        Map<String, Object> b = new HashMap<>();
        b.put("sellerType", "INDIVIDUAL");
        b.put("legalName", "Max Mustermann");
        b.put("addressStreet", "Hauptstr. 1");
        b.put("addressPostalCode", "10115");
        b.put("addressCity", "Berlin");
        b.put("addressCountry", "DE");
        b.put("taxIdentificationNumber", "12345678901");
        b.put("dateOfBirth", "1990-05-17");
        var resp = patch(b);
        assertThat(resp.getStatusCode().value()).as("%s", resp.getBody()).isEqualTo(200);
        assertThat(resp.getBody().get("sellerType")).isEqualTo("INDIVIDUAL");
    }

    @Test
    void flagOn_entityNeedsRegistrationNumber() {
        Map<String, Object> b = new HashMap<>();
        b.put("sellerType", "ENTITY");
        b.put("legalName", "Acme GmbH");
        b.put("addressStreet", "Hauptstr. 1");
        b.put("addressPostalCode", "10115");
        b.put("addressCity", "Berlin");
        b.put("addressCountry", "DE");
        b.put("taxNumber", "27/123/45678");
        var resp = patch(b);
        assertThat(resp.getStatusCode().value()).isEqualTo(400);
        assertThat((String) resp.getBody().get("message")).contains("businessRegistrationNumber");
    }
}
