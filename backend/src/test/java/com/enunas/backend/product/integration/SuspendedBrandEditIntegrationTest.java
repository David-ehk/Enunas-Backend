package com.enunas.backend.product.integration;

import com.enunas.backend.discount.integration.AbstractDiscountIntegrationTest;
import com.enunas.backend.product.ProductCatalogueCategory;
import com.enunas.backend.user.EmailService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpEntity;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpMethod;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.util.LinkedMultiValueMap;
import org.springframework.util.MultiValueMap;

import java.util.HashMap;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.http.HttpMethod.DELETE;
import static org.springframework.http.HttpMethod.PATCH;
import static org.springframework.http.HttpMethod.POST;
import static org.springframework.http.HttpMethod.PUT;

/**
 * A suspended brand cannot change what it sells (products, listings, variants, media, discount codes,
 * size charts), but finishes its open orders and returns and keeps its own profile up to date.
 */
@SuppressWarnings("rawtypes")
class SuspendedBrandEditIntegrationTest extends AbstractDiscountIntegrationTest {

    private static final String REFUSAL =
            "Deine Marke ist gesperrt. Produkte und Rabattcodes kannst du gerade nicht ändern.";
    private static final List<String> SHOP_TABLES = List.of("products", "product_colors", "product_variants",
            "listings", "product_images", "product_videos", "discount_codes", "size_charts", "size_chart_rows");

    // Shipping and reactivating a brand send mail.
    @MockitoBean private EmailService emailService;

    private BrandFixture acme;
    private String admin;
    private String brand;
    private long listing;
    private long variant;
    private long product;

    @BeforeEach
    void seed() {
        seedAdmin();
        admin = login("admin@it.local", "Admin123!");
        acme = seedBrand("Acme", "acme", "0.15");
        brand = login("acme@it.local", "Brand123!");
        listing = seedListing(acme.brand(), acme.user(), "100.00", 5);
        variant = idOf("SELECT variant_id FROM listings WHERE id = ?", listing);
        product = idOf("SELECT product_id FROM listings WHERE id = ?", listing);
    }

    // ── Refused ──────────────────────────────────────────────────────────────────────────────

    @Test
    void suspendedBrand_cannotCreateProduct() {
        setBrand("suspend");
        assertRefused(POST, "/products/create", newProduct());
    }

    @Test
    void suspendedBrand_cannotUpdateOrDeleteProduct() {
        // Without its listing the delete would go through, so no other guard can mask a missing check.
        jdbc.update("DELETE FROM listings WHERE id = ?", listing);
        setBrand("suspend");
        assertRefused(PUT, "/products/update/" + product, Map.of("name", "Renamed"));
        assertRefused(PUT, "/products/update/" + product, Map.of("status", "ARCHIVED"));
        assertRefused(DELETE, "/products/delete/" + product, null);
    }

    @Test
    void suspendedBrand_cannotChangeListings() {
        setBrand("suspend");
        String listings = "/products/" + product + "/listings";
        assertRefused(POST, listings, Map.of("variantId", variant, "priceInputMode", "GROSS",
                "price", "80.00", "currency", "EUR"));
        assertRefused(PUT, listings + "/" + listing, Map.of("price", "80.00"));
        assertRefused(DELETE, listings + "/" + listing, null);
    }

    @Test
    void suspendedBrand_cannotChangeVariants() {
        jdbc.update("DELETE FROM listings WHERE id = ?", listing);
        setBrand("suspend");
        String variants = "/products/" + product + "/variants";
        assertRefused(POST, variants, Map.of("color", "Red", "colorFamily", "RED", "size", "L", "stockQuantity", 3));
        assertRefused(PUT, variants + "/" + variant, Map.of("stockQuantity", 99));
        assertRefused(DELETE, variants + "/" + variant, null);
    }

    @Test
    void suspendedBrand_cannotChangeMedia() {
        String key = "products/" + product + "/images/a.jpg";
        long image = idOf("INSERT INTO product_images (product_id, storage_key, is_primary, display_order) "
                + "VALUES (?, 'products/1/images/a.jpg', true, 0) RETURNING id", product);
        long video = idOf("INSERT INTO product_videos (product_id, storage_key) "
                + "VALUES (?, 'products/1/videos/a.mp4') RETURNING id", product);
        setBrand("suspend");
        String media = "/products/" + product + "/media";
        assertRefused(POST, media + "/upload-url",
                Map.of("purpose", "PRODUCT_IMAGE", "contentType", "image/jpeg", "contentLength", 100));
        assertRefused(POST, media + "/images", Map.of("storageKey", key, "primary", false, "displayOrder", 1));
        assertRefused(PATCH, media + "/images/" + image, Map.of("altText", "New"));
        assertRefused(DELETE, media + "/images/" + image, null);
        assertRefused(POST, media + "/videos", Map.of("storageKey", key));
        assertRefused(DELETE, media + "/videos/" + video, null);
    }

    @Test
    void suspendedBrand_cannotCreateOrChangeDiscountCode() {
        long code = ((Number) createBrandDiscount(brand, Map.of("code", "ACME10", "percent", 0.10))
                .getBody().get("id")).longValue();
        setBrand("suspend");
        assertRefused(POST, "/brand/discounts", Map.of("code", "ACME15", "percent", 0.15));
        assertRefused(PUT, "/brand/discounts/" + code, Map.of("percent", 0.05));
    }

    @Test
    void suspendedBrand_cannotChangeSizeCharts() {
        long chart = ((Number) call(POST, "/brandpartner/size-charts", brand, sizeChart("Tops"))
                .getBody().get("id")).longValue();
        setBrand("suspend");
        assertRefused(POST, "/brandpartner/size-charts", sizeChart("Second"));
        assertRefused(PUT, "/brandpartner/size-charts/" + chart, sizeChart("Renamed"));
        assertRefused(DELETE, "/brandpartner/size-charts/" + chart, null);
    }

    /** They save nothing, but only serve the forms above and cost money per call. */
    @Test
    void suspendedBrand_cannotUseTheAiHelpers() {
        setBrand("suspend");
        assertRefused(POST, "/brandpartner/product-suggestions", Map.of("query", "black shirt"));
        assertRefused(POST, "/brandpartner/size-charts/extract", Map.of("text", "S 90-95, M 96-103"));

        HttpHeaders upload = auth(brand);
        upload.setContentType(MediaType.MULTIPART_FORM_DATA);
        MultiValueMap<String, Object> form = new LinkedMultiValueMap<>();
        form.add("text", "S 90-95, M 96-103");
        assertRefusal(rest.exchange("/brandpartner/size-charts/extract", POST,
                new HttpEntity<>(form, upload), Map.class), "upload");
    }

    // ── Still allowed ────────────────────────────────────────────────────────────────────────

    @Test
    void suspendedBrand_canStillShipAndHandleReturns() {
        seedCustomer();
        String customer = login("customer@it.local", "Customer123!");
        long order = orderId(postOrder(customer, null, List.of(item(listing, 1))));
        confirmPaid(order);
        setBrand("suspend");

        assertOk(POST, "/brand/orders/" + order + "/ship", brand, Map.of("carrier", "DHL", "trackingNumber", "T-1"));
        assertOk(PATCH, "/admin/orders/" + order + "/status?status=DELIVERED", admin, null);
        assertOk(POST, "/orders/" + order + "/return", customer, Map.of("reason", "NO_LONGER_WANTED"));
        String returnNumber = jdbc.queryForObject(
                "SELECT return_number FROM returns WHERE order_id = ?", String.class, order);
        assertOk(POST, "/admin/returns/" + returnNumber + "/approve", admin, null);
        assertOk(POST, "/brand/returns/" + returnNumber + "/label", brand, Map.of("carrier", "DHL",
                "trackingNumber", "R-1", "labelUrl", "https://example.com/label.pdf"));
        assertOk(POST, "/brand/returns/" + returnNumber + "/receive", brand, null);
    }

    @Test
    void suspendedBrand_canStillReportAShippingProblem() {
        seedCustomer();
        long order = orderId(postOrder(login("customer@it.local", "Customer123!"), null, List.of(item(listing, 1))));
        confirmPaid(order);
        setBrand("suspend");

        assertOk(POST, "/brand/orders/" + order + "/problem", brand, Map.of("description", "Paket beschädigt"));
        assertThat(jdbc.queryForObject("SELECT status FROM order_shipments WHERE order_id = ?", String.class, order))
                .isEqualTo("PROBLEM");
    }

    @Test
    void suspendedBrand_canStillReadItsOwnData() {
        seedCustomer();
        long order = orderId(postOrder(login("customer@it.local", "Customer123!"), null, List.of(item(listing, 1))));
        confirmPaid(order);
        createBrandDiscount(brand, Map.of("code", "ACME10", "percent", 0.10));
        assertOk(POST, "/brandpartner/size-charts", brand, sizeChart("Tops"));
        setBrand("suspend");

        assertReads("/products/my", jdbc.queryForObject("SELECT name FROM products WHERE id = ?", String.class, product));
        assertReads("/brand/orders", (String) orderRow(order).get("order_number"));
        assertReads("/brand/discounts", "ACME10");
        assertReads("/brandpartner/size-charts", "Tops");
        assertReads("/brandpartner/me", "Acme");
        assertReads("/brand/payouts", "[]");
    }

    @Test
    void suspendedBrand_canStillAnswerAWithdrawal() {
        seedCustomer();
        long order = orderId(postOrder(login("customer@it.local", "Customer123!"), null, List.of(item(listing, 1))));
        confirmPaid(order);
        long orderItem = ((Number) orderItemRows(order).get(0).get("id")).longValue();
        HttpHeaders anonymous = new HttpHeaders();
        anonymous.setContentType(MediaType.APPLICATION_JSON);
        assertThat(rest.exchange("/public/withdrawals", POST, new HttpEntity<>(Map.of(
                "orderNumber", orderRow(order).get("order_number"), "email", "customer@it.local",
                "itemIds", List.of(orderItem)), anonymous), Map.class).getStatusCode().is2xxSuccessful()).isTrue();
        setBrand("suspend");

        assertOk(POST, "/brand/orders/" + order + "/withdrawal/not-shipped", brand, null);
    }

    @Test
    void suspendedBrand_canStillEditReturnAddress() {
        setBrand("suspend");
        assertOk(PATCH, "/brandpartner/me", brand, Map.of("returnRecipient", "Lager", "returnStreet", "Neue Str. 1",
                "returnPostalCode", "10115", "returnCity", "Berlin", "returnCountry", "DE"));
        assertThat(jdbc.queryForObject("SELECT return_street FROM brand_partners WHERE id = ?", String.class,
                acme.brand().getId())).isEqualTo("Neue Str. 1");
    }

    @Test
    void adminCanStillEditAProductOfASuspendedBrand() {
        setBrand("suspend");
        assertOk(PATCH, "/admin/products/" + product, admin, Map.of("name", "Corrected"));
    }

    @Test
    void adminCanStillRemoveWhatASuspendedBrandSells() {
        long code = ((Number) createBrandDiscount(brand, Map.of("code", "ACME10", "percent", 0.10))
                .getBody().get("id")).longValue();
        long video = idOf("INSERT INTO product_videos (product_id, storage_key) "
                + "VALUES (?, 'products/1/videos/a.mp4') RETURNING id", product);
        jdbc.update("DELETE FROM listings WHERE id = ?", listing);
        setBrand("suspend");

        assertOk(POST, "/admin/discounts/" + code + "/block", admin, null);
        assertThat(jdbc.queryForObject("SELECT approval_status FROM discount_codes WHERE id = ?", String.class, code)).isEqualTo("BLOCKED");
        assertThat(call(DELETE, "/admin/products/" + product + "/videos/" + video, admin, null)
                .getStatusCode().value()).isEqualTo(204);
        assertThat(call(DELETE, "/admin/products/" + product, admin, null).getStatusCode().value()).isEqualTo(204);
        assertThat(productRepository.existsById(product)).isFalse();
    }

    /** Only a suspension closes the shop content; a brand still waiting for approval keeps its rights. */
    @Test
    void waitingBrand_canEdit() {
        jdbc.update("UPDATE brand_partners SET status = 'PENDING_REVIEW' WHERE id = ?", acme.brand().getId());
        assertOk(PUT, "/products/update/" + product, brand, Map.of("name", "Renamed"));
    }

    @Test
    void reactivatedBrand_canEditAgain() {
        setBrand("suspend");
        assertRefused(PUT, "/products/update/" + product, Map.of("name", "Renamed"));

        setBrand("approve");

        assertOk(PUT, "/products/update/" + product, brand, Map.of("name", "Renamed"));
        assertOk(PUT, "/products/" + product + "/listings/" + listing, brand, Map.of("price", "80.00"));
        assertThat(createBrandDiscount(brand, Map.of("code", "ACME10", "percent", 0.10)).getStatusCode().value())
                .isEqualTo(201);
    }

    /** Ownership comes first: nobody learns the state of a foreign brand, suspended or not themselves. */
    @Test
    void foreignProductOfSuspendedBrand_isRefusedAsForeign() {
        BrandFixture other = seedBrand("Other", "other", "0.15");
        long otherProduct = idOf("SELECT product_id FROM listings WHERE id = ?",
                seedListing(other.brand(), other.user(), "50.00", 5));
        String otherToken = login("other@it.local", "Brand123!");
        setBrand("suspend");

        assertForeign("/products/update/" + product, otherToken, Map.of("name", "Mine now"));
        assertForeign("/products/update/" + otherProduct, brand, Map.of("name", "Mine now"));
        assertForeign("/products/" + product + "/variants/" + variant, otherToken, Map.of("stockQuantity", 0));
        assertForeign("/products/" + product + "/listings/" + listing, otherToken, Map.of("price", "1.00"));
    }

    /** Discount codes have their own ownership check, so the order of the two checks is tested here again. */
    @Test
    void foreignDiscountCodeOfSuspendedBrand_isRefusedAsForeign() {
        long code = ((Number) createBrandDiscount(brand, Map.of("code", "ACME10", "percent", 0.10))
                .getBody().get("id")).longValue();
        seedBrand("Other", "other", "0.15");
        String otherToken = login("other@it.local", "Brand123!");
        setBrand("suspend");
        List<String> before = shopContent();

        ResponseEntity<Map> resp = call(PUT, "/brand/discounts/" + code, otherToken, Map.of("percent", 0.05));

        assertThat(resp.getStatusCode().value()).as("%s", resp.getBody()).isEqualTo(403);
        assertThat(resp.getBody().get("message")).isEqualTo("You do not own this discount code");
        assertThat(shopContent()).isEqualTo(before);
    }

    @Test
    void foreignSizeChartOfSuspendedBrand_isNotFound() {
        long chart = ((Number) call(POST, "/brandpartner/size-charts", brand, sizeChart("Tops"))
                .getBody().get("id")).longValue();
        seedBrand("Other", "other", "0.15");
        String otherToken = login("other@it.local", "Brand123!");
        setBrand("suspend");
        List<String> before = shopContent();

        for (HttpMethod method : List.of(PUT, DELETE)) {
            ResponseEntity<Map> resp = call(method, "/brandpartner/size-charts/" + chart, otherToken,
                    method == PUT ? sizeChart("Mine now") : null);
            assertThat(resp.getStatusCode().value()).as("%s: %s", method, resp.getBody()).isEqualTo(404);
            assertThat(resp.getBody().get("message")).isEqualTo("No size chart found with id: " + chart);
        }
        assertThat(shopContent()).isEqualTo(before);
    }

    // ── Helpers ──────────────────────────────────────────────────────────────────────────────

    private void assertReads(String path, String expected) {
        ResponseEntity<String> resp = rest.exchange(path, HttpMethod.GET, new HttpEntity<>(auth(brand)), String.class);
        assertThat(resp.getStatusCode().value()).as("%s: %s", path, resp.getBody()).isEqualTo(200);
        assertThat(resp.getBody()).as(path).contains(expected);
    }

    private void assertRefused(HttpMethod method, String path, Object body) {
        List<String> before = shopContent();
        assertRefusal(call(method, path, brand, body), method + " " + path);
        assertThat(shopContent()).as("%s %s changed the database", method, path).isEqualTo(before);
    }

    private static void assertRefusal(ResponseEntity<Map> resp, String call) {
        assertThat(resp.getStatusCode().value()).as("%s: %s", call, resp.getBody()).isEqualTo(409);
        assertThat(resp.getBody().get("message")).as(call).isEqualTo(REFUSAL);
    }

    private void assertForeign(String path, String token, Object body) {
        ResponseEntity<Map> resp = call(PUT, path, token, body);
        assertThat(resp.getStatusCode().value()).as("%s: %s", path, resp.getBody()).isEqualTo(403);
        assertThat(resp.getBody().get("message")).isEqualTo("You do not own this product");
    }

    private void assertOk(HttpMethod method, String path, String token, Object body) {
        ResponseEntity<Map> resp = call(method, path, token, body);
        assertThat(resp.getStatusCode().value()).as("%s %s: %s", method, path, resp.getBody()).isEqualTo(200);
    }

    private ResponseEntity<Map> call(HttpMethod method, String path, String token, Object body) {
        return rest.exchange(path, method, new HttpEntity<>(body, auth(token)), Map.class);
    }

    private void setBrand(String action) {
        assertOk(POST, "/admin/brands/" + acme.brand().getId() + "/" + action, admin, null);
    }

    private List<String> shopContent() {
        return SHOP_TABLES.stream().map(table -> table + ": " + jdbc.queryForObject(
                "SELECT string_agg(t::text, '|' ORDER BY t::text) FROM " + table + " t", String.class)).toList();
    }

    private long idOf(String sql, long arg) {
        return jdbc.queryForObject(sql, Long.class, arg);
    }

    private static Map<String, Object> newProduct() {
        return new HashMap<>(Map.of(
                "name", "Tee", "category", "CLOTHING",
                "catalogueCategory", List.of(ProductCatalogueCategory.values()[0].name()),
                "productType", "T_SHIRT", "gender", "MEN",
                "description", "A tee", "material", "Cotton", "originCountry", "PT",
                "careInstructions", "30 degrees",
                "variants", List.of(Map.of("size", "M", "color", "Black", "colorFamily", "BLACK", "stockQuantity", 1))));
    }

    private static Map<String, Object> sizeChart(String name) {
        return Map.of("name", name, "gender", "MEN", "kind", "TOP", "isDefault", false, "rows", List.of(
                Map.of("size", "S", "position", 0, "chestMin", 90, "chestMax", 95, "waistMin", 76, "waistMax", 81)));
    }
}
