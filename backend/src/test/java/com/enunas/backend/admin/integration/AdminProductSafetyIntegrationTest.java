package com.enunas.backend.admin.integration;

import com.enunas.backend.discount.integration.AbstractDiscountIntegrationTest;
import com.enunas.backend.product.Product;
import com.enunas.backend.product.ProductStatus;
import com.enunas.backend.user.EmailService;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpEntity;
import org.springframework.http.HttpMethod;
import org.springframework.http.ResponseEntity;
import org.springframework.test.context.bean.override.mockito.MockitoBean;

import java.time.LocalDate;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.contains;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;

class AdminProductSafetyIntegrationTest extends AbstractDiscountIntegrationTest {

    @MockitoBean
    private EmailService emailService;

    private Product seedProduct(BrandFixture f, String name, boolean safetyComplete) {
        if (safetyComplete) {
            f.brand().setAddressCountry("DE");
            f.brand().getOperators().setManufacturerName("Maker GmbH");
            f.brand().getOperators().setManufacturerAddress("Str. 1, 10115 Berlin");
            f.brand().getOperators().setManufacturerEmail("maker@it.local");
            brandPartnerRepository.save(f.brand());
        }
        return productRepository.save(Product.builder().name(name).slug(name.toLowerCase())
                .brand(f.brand()).creator(f.user()).status(ProductStatus.ACTIVE).build());
    }

    private String adminToken() {
        seedAdmin();
        return login("admin@it.local", "Admin123!");
    }

    @Test
    void approveIncompleteProduct_409ListsMissingFields() {
        String token = adminToken();
        Product p = seedProduct(seedBrand("B1", "b1", "0.15"), "Shirt", false);

        ResponseEntity<Map> resp = rest.exchange("/admin/products/" + p.getId() + "/approve",
                HttpMethod.POST, new HttpEntity<>(null, auth(token)), Map.class);

        assertThat(resp.getStatusCode().value()).isEqualTo(409);
        String msg = (String) resp.getBody().get("message");
        assertThat(msg).contains("Produktsicherheitsangaben unvollständig").contains("manufacturerName");
    }

    @Test
    void approveCompleteProduct_200() {
        String token = adminToken();
        Product p = seedProduct(seedBrand("B2", "b2", "0.15"), "Hoodie", true);

        ResponseEntity<Map> resp = rest.exchange("/admin/products/" + p.getId() + "/approve",
                HttpMethod.POST, new HttpEntity<>(null, auth(token)), Map.class);

        assertThat(resp.getStatusCode().value()).isEqualTo(200);
    }

    @Test
    @SuppressWarnings("unchecked")
    void incompleteList_showsIncompleteNotComplete() {
        String token = adminToken();
        Product bad = seedProduct(seedBrand("Bad", "bad", "0.15"), "BadShirt", false);
        seedProduct(seedBrand("Good", "good", "0.15"), "GoodShirt", true);

        ResponseEntity<List> resp = rest.exchange("/admin/products/safety-incomplete",
                HttpMethod.GET, new HttpEntity<>(null, auth(token)), List.class);

        List<Map<String, Object>> body = resp.getBody();
        assertThat(body).hasSize(1);
        assertThat(((Number) body.get(0).get("productId")).longValue()).isEqualTo(bad.getId());
        assertThat(body.get(0)).containsKeys("productName", "brandId", "brandName", "missingFields",
                "safetyReminderSentAt");
    }

    @Test
    void reminder_sendsOneMailWithDeadlineAndMarksBrand() {
        String token = adminToken();
        BrandFixture f = seedBrand("Rem", "rem", "0.15");
        seedProduct(f, "RemShirt", false);
        String deadline = LocalDate.now(ZoneId.of("Europe/Berlin")).plusDays(14)
                .format(DateTimeFormatter.ofPattern("dd.MM.yyyy"));

        ResponseEntity<Map> resp = rest.exchange("/admin/brands/" + f.brand().getId() + "/safety-reminder",
                HttpMethod.POST, new HttpEntity<>(null, auth(token)), Map.class);

        assertThat(resp.getStatusCode().is2xxSuccessful()).as("%s", resp.getBody()).isTrue();
        verify(emailService).sendPlainTextEmail(eq("rem@it.local"), anyString(), contains(deadline));
        assertThat(brandPartnerRepository.findById(f.brand().getId()).orElseThrow().getSafetyReminderSentAt())
                .isNotNull();
    }

    @Test
    void reminder_unknownBrand404_noIncomplete409() {
        String token = adminToken();
        BrandFixture f = seedBrand("Ok", "ok", "0.15");
        seedProduct(f, "OkShirt", true);

        assertThat(rest.exchange("/admin/brands/9999/safety-reminder", HttpMethod.POST,
                new HttpEntity<>(null, auth(token)), Map.class).getStatusCode().value()).isEqualTo(404);
        assertThat(rest.exchange("/admin/brands/" + f.brand().getId() + "/safety-reminder", HttpMethod.POST,
                new HttpEntity<>(null, auth(token)), Map.class).getStatusCode().value()).isEqualTo(409);
        verify(emailService, never()).sendPlainTextEmail(anyString(), anyString(), anyString());
    }
}
