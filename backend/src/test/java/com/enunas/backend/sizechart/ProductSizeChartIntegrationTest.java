package com.enunas.backend.sizechart;

import com.enunas.backend.discount.integration.AbstractDiscountIntegrationTest;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpEntity;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;

import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

/** Product attachment and the resolution order, end to end through the product endpoints. */
@SuppressWarnings({"rawtypes", "unchecked"})
class ProductSizeChartIntegrationTest extends AbstractDiscountIntegrationTest {

    private String tokenA;
    private String tokenB;
    private long productId;

    @BeforeEach
    void seed() {
        BrandFixture a = seedBrand("BrandA", "brand-a", "0.18");
        seedBrand("BrandB", "brand-b", "0.18");
        tokenA = login("brand-a@it.local", "Brand123!");
        tokenB = login("brand-b@it.local", "Brand123!");
        seedListing(a.brand(), a.user(), "119.00", 5);
        productId = jdbc.queryForObject("SELECT id FROM products", Long.class);
    }

    private long chart(String token, String gender, String kind, boolean isDefault) {
        ResponseEntity<Map> res = rest.exchange("/brandpartner/size-charts", HttpMethod.POST,
                new HttpEntity<>(SizeChartIntegrationTest.chart(gender + kind, gender, kind, isDefault), auth(token)),
                Map.class);
        return ((Number) res.getBody().get("id")).longValue();
    }

    private ResponseEntity<Map> update(Map<String, Object> body) {
        return rest.exchange("/products/update/" + productId, HttpMethod.PUT, new HttpEntity<>(body, auth(tokenA)), Map.class);
    }

    private Map detail() {
        return rest.getForObject("/products/" + productId, Map.class);
    }

    private Long resolvedId() {
        Map chart = (Map) detail().get("sizeChart");
        return chart == null ? null : ((Number) chart.get("id")).longValue();
    }

    private void product(String gender, String kind) {
        jdbc.update("UPDATE products SET gender = ?, garment_kind = ? WHERE id = ?", gender, kind, productId);
    }

    @Test
    void existingProduct_hasRegularFit_andNoChart() {
        assertThat(detail()).containsEntry("fit", "REGULAR").containsEntry("garmentKind", null)
                .containsEntry("sizeChartId", null).containsEntry("sizeChart", null);
    }

    @Test
    void explicitChart_wins_andClearSizeChartDetaches() {
        long brandDefault = chart(tokenA, "MEN", "TOP", true);
        long own = chart(tokenA, "WOMEN", "BOTTOM", false);
        product("MEN", "TOP");

        ResponseEntity<Map> res = update(Map.of("sizeChartId", own, "fit", "OVERSIZED"));
        assertThat(res.getStatusCode()).as("%s", res.getBody()).isEqualTo(HttpStatus.OK);
        assertThat(res.getBody()).containsEntry("fit", "OVERSIZED");
        assertThat(resolvedId()).isEqualTo(own);

        update(Map.of("clearSizeChart", true));
        assertThat(detail()).containsEntry("sizeChartId", null);
        assertThat(resolvedId()).isEqualTo(brandDefault);
    }

    @Test
    void unisexProduct_prefersUnisexDefault_thenMen() {
        long men = chart(tokenA, "MEN", "TOP", true);
        product("UNISEX", "TOP");
        assertThat(resolvedId()).isEqualTo(men);

        long unisex = chart(tokenA, "UNISEX", "TOP", true);
        assertThat(resolvedId()).isEqualTo(unisex);

        product("OTHER", "TOP");
        assertThat(resolvedId()).isEqualTo(unisex);
    }

    @Test
    void noMatch_isNull() {
        chart(tokenA, "MEN", "TOP", true);
        chart(tokenB, "WOMEN", "TOP", true);
        product("WOMEN", "TOP");
        assertThat(resolvedId()).isNull();
        product("MEN", "BOTTOM");
        assertThat(resolvedId()).isNull();
        product("MEN", null);
        assertThat(resolvedId()).isNull();
    }

    @Test
    void foreignOrUnknownChart_andUnknownFit_400() {
        long foreign = chart(tokenB, "MEN", "TOP", false);

        assertThat(update(Map.of("sizeChartId", foreign)).getStatusCode()).isEqualTo(HttpStatus.BAD_REQUEST);
        assertThat(update(Map.of("sizeChartId", 999999)).getStatusCode()).isEqualTo(HttpStatus.BAD_REQUEST);
        assertThat(update(Map.of("fit", "BAGGY")).getStatusCode()).isEqualTo(HttpStatus.BAD_REQUEST);
    }

    @Test
    void createProduct_acceptsTheNewFields_andRejectsAForeignChart() {
        jdbc.update("UPDATE brand_partners SET address_country = 'DE', manufacturer_name = 'BrandA GmbH', " +
                "manufacturer_address = 'Musterweg 1', manufacturer_email = 'info@brand-a.example' " +
                "WHERE slug = 'brand-a'");
        long own = chart(tokenA, "MEN", "TOP", false);
        Map<String, Object> body = new java.util.HashMap<>(Map.of(
                "name", "Tee", "category", "CLOTHING", "catalogueCategory",
                List.of(com.enunas.backend.product.ProductCatalogueCategory.values()[0].name()),
                "productType", "T_SHIRT", "gender", "MEN", "garmentKind", "TOP", "fit", "SLIM"));
        body.put("variants", List.of(Map.of("size", "M", "color", "Black", "colorFamily", "BLACK", "stockQuantity", 1)));
        body.put("sizeChartId", own);
        body.putAll(Map.of("description", "A tee", "material", "Cotton", "originCountry", "PT",
                "careInstructions", "30 degrees"));

        ResponseEntity<Map> created = rest.exchange("/products/create", HttpMethod.POST,
                new HttpEntity<>(body, auth(tokenA)), Map.class);
        assertThat(created.getStatusCode().is2xxSuccessful()).as("%s", created.getBody()).isTrue();
        assertThat(created.getBody()).containsEntry("garmentKind", "TOP").containsEntry("fit", "SLIM");
        assertThat((Map) created.getBody().get("sizeChart")).isNotNull();

        body.put("sizeChartId", chart(tokenB, "MEN", "TOP", false));
        assertThat(rest.exchange("/products/create", HttpMethod.POST, new HttpEntity<>(body, auth(tokenA)), Map.class)
                .getStatusCode()).isEqualTo(HttpStatus.BAD_REQUEST);
    }

    @Test
    void lists_carryOnlyTheExplicitId() {
        long own = chart(tokenA, "MEN", "TOP", false);
        update(Map.of("sizeChartId", own));

        Map page = rest.getForObject("/products", Map.class);
        Map first = ((List<Map>) page.get("content")).get(0);

        assertThat(((Number) first.get("sizeChartId")).longValue()).isEqualTo(own);
        assertThat(first).containsEntry("sizeChart", null);
    }
}
