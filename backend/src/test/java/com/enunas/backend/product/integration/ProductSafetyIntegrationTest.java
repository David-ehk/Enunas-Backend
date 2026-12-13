package com.enunas.backend.product.integration;

import com.enunas.backend.admin.AdminService;
import com.enunas.backend.brandpartner.BrandPartnerService;
import com.enunas.backend.brandpartner.dto.AdminBrandMasterDataDto;
import com.enunas.backend.brandpartner.dto.UpdateBrandPartnerDto;
import com.enunas.backend.discount.integration.AbstractDiscountIntegrationTest;
import com.enunas.backend.product.ProductStatus;
import com.enunas.backend.product.dto.EconomicOperatorsRequest;
import com.enunas.backend.product.dto.UpdateProductDto;
import com.enunas.backend.user.User;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.context.SecurityContextHolder;
import com.enunas.backend.product.Product;
import com.enunas.backend.product.ProductCatalogueCategory;
import com.enunas.backend.product.productlisting.ProductListing;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpEntity;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;

import java.util.HashMap;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class ProductSafetyIntegrationTest extends AbstractDiscountIntegrationTest {

    @Test
    @SuppressWarnings("unchecked")
    void singleProductCarriesProductSafety_listDoesNot() {
        BrandFixture brand = seedBrand("Acme", "acme", "0.15");
        long listingId = seedListing(brand.brand(), brand.user(), "89.00", 5);
        ProductListing listing = productListingRepository.findById(listingId).orElseThrow();
        Product product = productRepository.findById(listing.getProduct().getId()).orElseThrow();
        product.getOperators().setManufacturerName("Acme GmbH");
        product.setProducerGuaranteeYears(5);
        productRepository.saveAndFlush(product);

        Map<String, Object> single = rest.getForEntity("/products/" + product.getId(), Map.class).getBody();
        Map<String, Object> safety = (Map<String, Object>) single.get("productSafety");
        assertThat(safety.get("manufacturerName")).isEqualTo("Acme GmbH");
        assertThat(safety.get("complete")).isEqualTo(false);
        assertThat(safety).doesNotContainKey("missingFields");
        assertThat(single.get("producerGuaranteeYears")).isEqualTo(5);

        List<Map<String, Object>> rows = (List<Map<String, Object>>) rest.getForEntity("/products", Map.class)
                .getBody().get("content");
        Map<String, Object> row = rows.stream()
                .filter(p -> ((Number) p.get("id")).longValue() == product.getId()).findFirst().orElseThrow();
        assertThat(row.get("productSafety")).isNull();
        assertThat(row.get("producerGuaranteeYears")).isEqualTo(5);
    }

    @Test
    void createWithoutManufacturerData_isRejectedAndStoresNothing() {
        String token = euBrandToken();

        ResponseEntity<Map> res = create(token, newProduct());

        assertThat(res.getStatusCode()).isEqualTo(HttpStatus.CONFLICT);
        assertThat((String) res.getBody().get("message")).isEqualTo(
                "Produktsicherheitsangaben unvollständig: manufacturerName, manufacturerAddress, manufacturerEmail");
        assertThat(productRepository.count()).isZero();
    }

    @Test
    void createWithManufacturerDataOnTheProduct_succeeds() {
        String token = euBrandToken();
        Map<String, Object> body = newProduct();
        body.put("manufacturerName", "Acme GmbH");
        body.put("manufacturerAddress", "Musterweg 1, 80331 München");
        body.put("manufacturerEmail", "info@acme.example");

        assertThat(create(token, body).getStatusCode()).isEqualTo(HttpStatus.CREATED);
    }

    // ===== Bypasses: an ACTIVE product must not become or stay incomplete =====

    private static final String INCOMPLETE = "Produktsicherheitsangaben unvollständig: ";

    @Autowired private AdminService adminService;
    @Autowired private BrandPartnerService brandPartnerService;

    @Test
    void brandCannotReactivateAnIncompleteProduct() {
        BrandFixture brand = euBrand();
        long id = seedProduct(brand);
        jdbc.update("UPDATE products SET status = 'INACTIVE' WHERE id = ?", id);

        ResponseEntity<Map> res = update(id, Map.of("status", "ACTIVE"));

        assertThat(res.getStatusCode()).isEqualTo(HttpStatus.CONFLICT);
        assertThat((String) res.getBody().get("message"))
                .isEqualTo(INCOMPLETE + "manufacturerName, manufacturerAddress, manufacturerEmail");
        assertThat(column(id, "status")).isEqualTo("INACTIVE");
    }

    @Test
    void brandCanReactivateWhenTheSameRequestSuppliesTheData() {
        BrandFixture brand = euBrand();
        long id = seedProduct(brand);
        jdbc.update("UPDATE products SET status = 'INACTIVE' WHERE id = ?", id);

        ResponseEntity<Map> res = update(id, Map.of("status", "ACTIVE", "manufacturerName", "Acme GmbH",
                "manufacturerAddress", "Musterweg 1", "manufacturerEmail", "info@acme.example"));

        assertThat(res.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(column(id, "status")).isEqualTo("ACTIVE");
    }

    @Test
    void adminUpdateCannotActivateAnIncompleteProduct() {
        BrandFixture brand = euBrand();
        long id = seedProduct(brand);
        jdbc.update("UPDATE products SET status = 'SUSPENDED' WHERE id = ?", id);
        UpdateProductDto dto = new UpdateProductDto();
        dto.setStatus(ProductStatus.ACTIVE);

        assertThatThrownBy(() -> asUser(seedAdmin(), () -> adminService.updateProduct(id, dto)))
                .isInstanceOf(IllegalStateException.class).hasMessageStartingWith(INCOMPLETE);
        assertThat(column(id, "status")).isEqualTo("SUSPENDED");
    }

    @Test
    void blankingASafetyFieldOnAnActiveProductIsRejected() {
        BrandFixture brand = euBrand();
        long id = seedProduct(brand);
        completeProduct(id);

        ResponseEntity<Map> res = update(id, Map.of("manufacturerName", ""));

        assertThat(res.getStatusCode()).isEqualTo(HttpStatus.CONFLICT);
        assertThat((String) res.getBody().get("message")).isEqualTo(INCOMPLETE + "manufacturerName");
        assertThat(column(id, "manufacturer_name")).isEqualTo("Acme GmbH");
    }

    @Test
    void unrelatedEditOfAnIncompleteProductStillWorks() {
        BrandFixture brand = euBrand();
        long id = seedProduct(brand);

        // "" on an already-missing field takes nothing away, so it must not block the edit either.
        ResponseEntity<Map> res = update(id, Map.of("description", "New text", "manufacturerName", ""));

        assertThat(res.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(column(id, "description")).isEqualTo("New text");
    }

    @Test
    void brandDefaultsCannotBeBlankedWhileActiveProductsRelyOnThem() {
        BrandFixture brand = euBrandWithDefaults();
        seedProduct(brand);
        UpdateBrandPartnerDto dto = new UpdateBrandPartnerDto();
        dto.setOperators(manufacturerName(""));

        assertThatThrownBy(() -> asUser(brand.user(), () -> brandPartnerService.updateMyProfile(dto, brand.user())))
                .isInstanceOf(IllegalStateException.class).hasMessage(INCOMPLETE + "manufacturerName");
        assertThat(brandName(brand)).isEqualTo("Acme GmbH");
    }

    @Test
    void adminMasterDataCannotBlankDefaultsThatActiveProductsRelyOn() {
        BrandFixture brand = euBrandWithDefaults();
        seedProduct(brand);
        AdminBrandMasterDataDto dto = new AdminBrandMasterDataDto();
        dto.setLegalName("Acme GmbH");
        dto.setAddressStreet("Musterweg 1");
        dto.setAddressPostalCode("80331");
        dto.setAddressCity("München");
        dto.setAddressCountry("DE");
        dto.setOperators(manufacturerName(""));

        assertThatThrownBy(() -> brandPartnerService.updateBrandMasterData(brand.brand().getId(), dto))
                .isInstanceOf(IllegalStateException.class).hasMessage(INCOMPLETE + "manufacturerName");
        assertThat(brandName(brand)).isEqualTo("Acme GmbH");
    }

    @Test
    void brandDefaultsMayBeBlankedWhenNoActiveProductRelyOnThem() {
        BrandFixture brand = euBrandWithDefaults();
        long id = seedProduct(brand);
        jdbc.update("UPDATE products SET status = 'ARCHIVED' WHERE id = ?", id);
        UpdateBrandPartnerDto dto = new UpdateBrandPartnerDto();
        dto.setOperators(manufacturerName(""));

        asUser(brand.user(), () -> brandPartnerService.updateMyProfile(dto, brand.user()));

        assertThat(brandName(brand)).isEmpty();
    }

    // ===== Required product fields =====

    @Test
    void blankingARequiredFieldIsRejected() {
        BrandFixture brand = euBrand();
        long id = seedProduct(brand);

        for (String field : List.of("description", "material", "originCountry", "careInstructions")) {
            ResponseEntity<Map> res = update(id, Map.of(field, "  "));
            assertThat(res.getStatusCode()).as(field).isEqualTo(HttpStatus.BAD_REQUEST);
            assertThat((String) res.getBody().get("message")).isEqualTo(field + ": must not be blank");
        }
    }

    @Test
    void blankRequiredFieldOnCreate_answersTheSameTextAsOnUpdate_whateverTheBrowserLanguage() {
        HttpHeaders headers = auth(euBrandToken());
        headers.set(HttpHeaders.ACCEPT_LANGUAGE, "de");
        for (String field : List.of("description", "material", "originCountry", "careInstructions")) {
            Map<String, Object> body = newProduct();
            body.put(field, " ");
            ResponseEntity<Map> res = rest.exchange("/products/create", HttpMethod.POST,
                    new HttpEntity<>(body, headers), Map.class);
            assertThat((String) res.getBody().get("message")).isEqualTo(field + ": must not be blank");
        }
    }

    /** The dashboard reads this instead of re-deriving the rule; it must match the create gate. */
    @Test
    @SuppressWarnings("unchecked")
    void ownProfileListsMissingDefaults_withTheSameCountryFallbackAsTheCreateGate() {
        BrandFixture brand = seedBrand("Acme", "acme", "0.15");
        long id = brand.brand().getId();
        String token = login("acme@it.local", "Brand123!");
        java.util.function.Supplier<List<String>> missing = () -> (List<String>) rest.exchange(
                "/brandpartner/me", HttpMethod.GET, new HttpEntity<>(auth(token)), Map.class)
                .getBody().get("missingSafetyDefaults");

        // No address country: the registration country decides, as in Product#missingSafetyFields.
        jdbc.update("UPDATE brand_partners SET address_country = NULL, country = 'US' WHERE id = ?", id);
        assertThat(missing.get()).containsExactly("manufacturerName", "manufacturerAddress", "manufacturerEmail",
                "euResponsibleName", "euResponsibleAddress", "euResponsibleEmail");

        jdbc.update("UPDATE brand_partners SET country = 'DE' WHERE id = ?", id);
        assertThat(missing.get()).containsExactly("manufacturerName", "manufacturerAddress", "manufacturerEmail");

        jdbc.update("UPDATE brand_partners SET manufacturer_name = 'Acme GmbH', manufacturer_address = ' ', " +
                "manufacturer_email = 'info@acme.example' WHERE id = ?", id);
        assertThat(missing.get()).as("blank counts as missing").containsExactly("manufacturerAddress");

        jdbc.update("UPDATE brand_partners SET manufacturer_address = 'Musterweg 1' WHERE id = ?", id);
        assertThat(missing.get()).isEmpty();
    }

    private void asUser(User user, Runnable action) {
        SecurityContextHolder.getContext().setAuthentication(
                new UsernamePasswordAuthenticationToken(user, null, user.getAuthorities()));
        try {
            action.run();
        } finally {
            SecurityContextHolder.clearContext();
        }
    }

    private static EconomicOperatorsRequest manufacturerName(String value) {
        return new EconomicOperatorsRequest(value, null, null, null, null, null);
    }

    private BrandFixture euBrand() {
        BrandFixture brand = seedBrand("Acme", "acme", "0.15");
        brand.brand().setAddressCountry("DE");
        brandPartnerRepository.saveAndFlush(brand.brand());
        return brand;
    }

    private BrandFixture euBrandWithDefaults() {
        BrandFixture brand = euBrand();
        jdbc.update("UPDATE brand_partners SET manufacturer_name = 'Acme GmbH', " +
                "manufacturer_address = 'Musterweg 1', manufacturer_email = 'info@acme.example' WHERE id = ?",
                brand.brand().getId());
        return brand;
    }

    private String brandName(BrandFixture brand) {
        return jdbc.queryForObject("SELECT manufacturer_name FROM brand_partners WHERE id = ?",
                String.class, brand.brand().getId());
    }

    private long seedProduct(BrandFixture brand) {
        long listingId = seedListing(brand.brand(), brand.user(), "89.00", 5);
        return jdbc.queryForObject("SELECT product_id FROM listings WHERE id = ?", Long.class, listingId);
    }

    private void completeProduct(long id) {
        jdbc.update("UPDATE products SET manufacturer_name = 'Acme GmbH', manufacturer_address = 'Musterweg 1', " +
                "manufacturer_email = 'info@acme.example' WHERE id = ?", id);
    }

    private String column(long id, String column) {
        return jdbc.queryForObject("SELECT " + column + " FROM products WHERE id = ?", String.class, id);
    }

    private ResponseEntity<Map> update(long id, Map<String, Object> body) {
        return rest.exchange("/products/update/" + id, HttpMethod.PUT,
                new HttpEntity<>(body, auth(login("acme@it.local", "Brand123!"))), Map.class);
    }

    private String euBrandToken() {
        euBrand();
        return login("acme@it.local", "Brand123!");
    }

    private Map<String, Object> newProduct() {
        return new HashMap<>(Map.of(
                "name", "Tee", "category", "CLOTHING",
                "catalogueCategory", List.of(ProductCatalogueCategory.values()[0].name()),
                "productType", "T_SHIRT", "gender", "MEN",
                "description", "A tee", "material", "Cotton", "originCountry", "PT",
                "careInstructions", "30 degrees",
                "variants", List.of(Map.of("size", "M", "color", "Black", "colorFamily", "BLACK", "stockQuantity", 1))));
    }

    private ResponseEntity<Map> create(String token, Map<String, Object> body) {
        return rest.exchange("/products/create", HttpMethod.POST, new HttpEntity<>(body, auth(token)), Map.class);
    }
}
