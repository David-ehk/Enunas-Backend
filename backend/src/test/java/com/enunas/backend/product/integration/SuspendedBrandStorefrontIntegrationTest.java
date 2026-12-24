package com.enunas.backend.product.integration;

import com.enunas.backend.discount.integration.AbstractDiscountIntegrationTest;
import com.enunas.backend.user.EmailService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.http.HttpEntity;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpMethod;
import org.springframework.http.ResponseEntity;
import org.springframework.test.context.bean.override.mockito.MockitoBean;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Only an active brand may be shown to visitors (ISS-0071): while a brand is suspended its products
 * are found nowhere on the storefront, and everything is back after reactivation. The brand itself
 * and admins keep seeing them. Buying is covered by UnavailableProductCheckoutIntegrationTest.
 */
@SuppressWarnings({"rawtypes", "unchecked"})
class SuspendedBrandStorefrontIntegrationTest extends AbstractDiscountIntegrationTest {

    // Reactivating a brand sends mail.
    @MockitoBean private EmailService emailService;

    private BrandFixture acme;
    private String admin;
    private long listing;
    private long product;
    private long otherProduct;

    @BeforeEach
    void seed() {
        seedAdmin();
        admin = login("admin@it.local", "Admin123!");
        acme = seedBrand("Acme", "acme", "0.15");
        listing = seedListing(acme.brand(), acme.user(), "100.00", 5);
        product = productOf(listing);
        BrandFixture other = seedBrand("Other", "other", "0.15");
        otherProduct = productOf(seedListing(other.brand(), other.user(), "50.00", 5));
    }

    // ── Lists ────────────────────────────────────────────────────────────────────────────────

    @ParameterizedTest
    @ValueSource(strings = {"/products", "/products/search?keyword=Prod", "/products/search?keyword=Acme",
            "/products/category/CLOTHING", "/products/color-family/BLACK"})
    void lists_dropTheProductWhileSuspended_andShowItAgainAfterwards(String url) {
        assertThat(pageIds(url)).contains(product);

        setBrand("suspend");
        assertThat(pageIds(url)).doesNotContain(product);

        setBrand("approve");
        assertThat(pageIds(url)).contains(product);
    }

    @Test
    void lists_keepTheProductsOfOtherBrands() {
        setBrand("suspend");
        assertThat(pageIds("/products")).containsExactly(otherProduct);
    }

    /** A Coming Soon product has no open listing and takes another branch of the rule. */
    @Test
    void comingSoonProduct_isHiddenToo() {
        jdbc.update("UPDATE products SET release_date = ? WHERE id = ?", LocalDate.now().plusDays(30), product);
        assertThat(pageIds("/products")).contains(product);
        assertThat(status("/products/" + product, null)).isEqualTo(200);

        setBrand("suspend");

        assertThat(pageIds("/products")).doesNotContain(product);
        assertThat(status("/products/" + product, null)).isEqualTo(404);
    }

    // ── Direct links ─────────────────────────────────────────────────────────────────────────

    @Test
    void directLinks_answer404WhileSuspended_alsoForACustomer_andWorkAgainAfterwards() {
        seedCustomer();
        String customer = login("customer@it.local", "Customer123!");
        String sku = jdbc.queryForObject("SELECT sku FROM product_colors WHERE product_id = ?", String.class, product);
        String slug = jdbc.queryForObject("SELECT slug FROM products WHERE id = ?", String.class, product);
        List<String> links = List.of("/products/" + product, "/products/slug/" + slug, "/products/sku/" + sku,
                "/listings/" + listing);

        setBrand("suspend");
        for (String link : links) {
            assertThat(status(link, null)).as("anonymous %s", link).isEqualTo(404);
            assertThat(status(link, customer)).as("customer %s", link).isEqualTo(404);
        }

        setBrand("approve");
        for (String link : links) {
            assertThat(status(link, null)).as("reactivated %s", link).isEqualTo(200);
        }
    }

    @Test
    void listingFeed_dropsTheListing() {
        assertThat(pageIds("/listings")).contains(listing);
        setBrand("suspend");
        assertThat(pageIds("/listings")).doesNotContain(listing);
    }

    /** Listings, stock per variant and media: empty like an unknown product, for visitors only. */
    @ParameterizedTest
    @ValueSource(strings = {"listings", "variants", "media/images", "media/videos"})
    void partsOfTheProduct_areEmptyForVisitors_butNotForTheBrandOrAnAdmin(String part) {
        seedMedia();
        String url = "/products/" + product + "/" + part;
        String brand = login("acme@it.local", "Brand123!");
        assertThat(list(url, null)).hasSize(1);

        setBrand("suspend");

        assertThat(list(url, null)).isEmpty();
        assertThat(list(url, login("other@it.local", "Brand123!"))).as("another brand").isEmpty();
        assertThat(list(url, brand)).as("the brand itself").hasSize(1);
        assertThat(list(url, admin)).as("admin").hasSize(1);

        setBrand("approve");
        assertThat(list(url, null)).hasSize(1);
    }

    /** The same gate for a product an admin has hidden: stock and photos leaked here before. */
    @ParameterizedTest
    @ValueSource(strings = {"variants", "media/images", "media/videos"})
    void partsOfAHiddenProduct_areEmptyForVisitors(String part) {
        seedMedia();
        jdbc.update("UPDATE products SET status = 'SUSPENDED' WHERE id = ?", product);
        assertThat(list("/products/" + product + "/" + part, null)).isEmpty();
    }

    // ── Suggestions ──────────────────────────────────────────────────────────────────────────

    @Test
    void curatedListsAndRecommendations_skipTheProduct_andKeepItForTheAdmin() {
        List<String> both = List.of(String.valueOf(product), String.valueOf(otherProduct));
        rest.exchange("/admin/storefront/curation", HttpMethod.PUT, new HttpEntity<>(Map.of(
                "trendy", both, "drops", both, "cartUpsell", both,
                "recommendations", Map.of("streetwear", both)), auth(admin)), Map.class);

        setBrand("suspend");

        Map shown = rest.getForObject("/storefront/curation", Map.class);
        List<String> onlyOther = List.of(String.valueOf(otherProduct));
        assertThat(shown.get("trendy")).isEqualTo(onlyOther);
        assertThat(shown.get("drops")).isEqualTo(onlyOther);
        assertThat(shown.get("cartUpsell")).isEqualTo(onlyOther);
        assertThat(((Map) shown.get("recommendations")).get("streetwear")).isEqualTo(onlyOther);
        Map recommended = rest.getForObject("/storefront/recommendations", Map.class);
        assertThat(ids((List) recommended.get("products"))).containsExactly(otherProduct);

        Map stored = get("/admin/storefront/curation", admin).getBody();
        assertThat(stored.get("trendy")).as("nothing is lost for the reactivation").isEqualTo(both);
    }

    @Test
    void completeTheLookOfAnotherBrand_leavesTheProductOut_inDetailAndList() {
        completeTheLook(otherProduct, product);
        assertThat(lookIds(rest.getForObject("/products/" + otherProduct, Map.class))).containsExactly(product);

        setBrand("suspend");

        assertThat(lookIds(rest.getForObject("/products/" + otherProduct, Map.class))).isEmpty();
        List<Map> page = (List<Map>) rest.getForObject("/products", Map.class).get("content");
        assertThat(lookIds(page.get(0))).isEmpty();
        assertThat(lookIds(get("/products/" + otherProduct, login("other@it.local", "Brand123!")).getBody()))
                .as("the referring brand still sees its own selection").containsExactly(product);
    }

    /** Not only a suspended brand: an archived product must not hang on in another product's look. */
    @Test
    void completeTheLook_leavesAnArchivedProductOut() {
        completeTheLook(otherProduct, product);
        jdbc.update("UPDATE products SET status = 'ARCHIVED' WHERE id = ?", product);
        assertThat(lookIds(rest.getForObject("/products/" + otherProduct, Map.class))).isEmpty();
    }

    // ── Dashboards ───────────────────────────────────────────────────────────────────────────

    @Test
    void theBrandAndAdmins_stillSeeProductAndPrice() {
        String brand = login("acme@it.local", "Brand123!");
        setBrand("suspend");

        List<Map> mine = list("/products/my", brand);
        assertThat(ids(mine)).containsExactly(product);
        assertThat(price(mine.get(0))).isEqualByComparingTo("100.00");

        for (String token : List.of(brand, admin)) {
            ResponseEntity<Map> detail = get("/products/" + product, token);
            assertThat(detail.getStatusCode().value()).isEqualTo(200);
            assertThat(price(detail.getBody())).isEqualByComparingTo("100.00");
            assertThat(status("/listings/" + listing, token)).isEqualTo(200);
        }
        assertThat(ids((List) get("/admin/products", admin).getBody().get("content"))).contains(product);
    }

    // ── Helpers ──────────────────────────────────────────────────────────────────────────────

    private void setBrand(String action) {
        ResponseEntity<Map> resp = rest.exchange("/admin/brands/" + acme.brand().getId() + "/" + action,
                HttpMethod.POST, new HttpEntity<>(auth(admin)), Map.class);
        assertThat(resp.getStatusCode().value()).as("%s: %s", action, resp.getBody()).isEqualTo(200);
    }

    private long productOf(long listingId) {
        return jdbc.queryForObject("SELECT product_id FROM listings WHERE id = ?", Long.class, listingId);
    }

    private void seedMedia() {
        jdbc.update("INSERT INTO product_images (product_id, storage_key, is_primary, display_order) "
                + "VALUES (?, 'products/1/images/a.jpg', true, 0)", product);
        jdbc.update("INSERT INTO product_videos (product_id, storage_key) VALUES (?, 'products/1/videos/a.mp4')", product);
    }

    private void completeTheLook(long from, long to) {
        jdbc.update("UPDATE products SET complete_the_look_enabled = true WHERE id = ?", from);
        jdbc.update("INSERT INTO product_complete_the_look (product_id, related_product_id) VALUES (?, ?)", from, to);
    }

    private ResponseEntity<Map> get(String url, String token) {
        return rest.exchange(url, HttpMethod.GET,
                new HttpEntity<>(token == null ? new HttpHeaders() : auth(token)), Map.class);
    }

    private int status(String url, String token) {
        return get(url, token).getStatusCode().value();
    }

    private List<Map> list(String url, String token) {
        ResponseEntity<List> resp = rest.exchange(url, HttpMethod.GET,
                new HttpEntity<>(token == null ? new HttpHeaders() : auth(token)), List.class);
        assertThat(resp.getStatusCode().value()).isEqualTo(200);
        return resp.getBody();
    }

    private List<Long> pageIds(String url) {
        return ids((List) rest.getForObject(url, Map.class).get("content"));
    }

    private static List<Long> lookIds(Map product) {
        return ids((List) product.get("completeTheLookProducts"));
    }

    private static List<Long> ids(List<Map> rows) {
        return rows.stream().map(r -> ((Number) r.get("id")).longValue()).toList();
    }

    private static BigDecimal price(Map product) {
        return new BigDecimal(String.valueOf(product.get("price")));
    }
}
