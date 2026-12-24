package com.enunas.backend.article;

import com.enunas.backend.brandpartner.BrandStatus;
import com.enunas.backend.discount.integration.AbstractDiscountIntegrationTest;
import com.enunas.backend.product.ProductStatus;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.core.ParameterizedTypeReference;
import org.springframework.http.HttpEntity;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;

import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

class ArticlePublicIntegrationTest extends AbstractDiscountIntegrationTest {

    private String adminToken;
    private long brandA, brandB, product1, product2;

    @BeforeEach
    void seed() {
        jdbc.update("DELETE FROM articles");
        seedAdmin();
        adminToken = login("admin@it.local", "Admin123!");
        BrandFixture a = seedBrand("Alpha", "alpha", "20.00");
        BrandFixture b = seedBrand("Beta", "beta", "20.00");
        a.brand().setWebsiteUrl("https://alpha.example");
        brandPartnerRepository.save(a.brand());
        brandA = a.brand().getId();
        brandB = b.brand().getId();
        product1 = productOf(seedListing(a.brand(), a.user(), "29.95", 5));
        product2 = productOf(seedListing(a.brand(), a.user(), "39.95", 5));
    }

    private long productOf(long listingId) {
        return productListingRepository.findById(listingId).get().getProduct().getId();
    }

    private ResponseEntity<Map<String, Object>> get(String url, String token) {
        HttpHeaders h = token == null ? new HttpHeaders() : auth(token);
        return rest.exchange(url, HttpMethod.GET, new HttpEntity<>(h), new ParameterizedTypeReference<>() {});
    }

    private ResponseEntity<List<Map<String, Object>>> getList(String url) {
        return rest.exchange(url, HttpMethod.GET, new HttpEntity<>(new HttpHeaders()), new ParameterizedTypeReference<>() {});
    }

    private ResponseEntity<Map<String, Object>> admin(HttpMethod m, String url, Object body) {
        HttpHeaders h = auth(adminToken);
        h.setContentType(MediaType.APPLICATION_JSON);
        return rest.exchange(url, m, new HttpEntity<>(body, h), new ParameterizedTypeReference<>() {});
    }

    /** Creates, fills and publishes an article through the admin API; returns its id. */
    private long publish(String title, List<Long> brandIds, List<Long> productIds) {
        long id = ((Number) admin(HttpMethod.POST, "/admin/articles", Map.of("title", title)).getBody().get("id")).longValue();
        admin(HttpMethod.PUT, "/admin/articles/" + id, Map.of(
                "title", title, "summary", "Kurz", "bodyMarkdown", "# Text",
                "faqs", List.of(Map.of("question", "q2", "answer", "a2"), Map.of("question", "q1", "answer", "a1")),
                "brandIds", brandIds, "productIds", productIds));
        admin(HttpMethod.POST, "/admin/articles/" + id + "/publish", null);
        return id;
    }

    @SuppressWarnings("unchecked")
    private static List<Map<String, Object>> content(ResponseEntity<Map<String, Object>> page) {
        return (List<Map<String, Object>>) page.getBody().get("content");
    }

    @Test
    void publicList_onlyPublished_newestFirst() {
        publish("Aelter", List.of(), List.of());
        publish("Neuer", List.of(), List.of());
        admin(HttpMethod.POST, "/admin/articles", Map.of("title", "Nur Entwurf"));

        var page = get("/articles", null);

        assertThat(page.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(content(page)).extracting(c -> c.get("title")).containsExactly("Neuer", "Aelter");
    }

    @Test
    void publicList_filtersByBrandSlug() {
        publish("Alpha Story", List.of(brandA), List.of());
        publish("Beta Story", List.of(brandB), List.of());
        publish("Guide", List.of(brandA, brandB), List.of());

        var page = get("/articles?brandSlug=alpha", null);

        assertThat(content(page)).extracting(c -> c.get("title")).containsExactlyInAnyOrder("Alpha Story", "Guide");
    }

    @Test
    void publicList_inactiveBrandSlugIsEmpty() {
        publish("Alpha Story", List.of(brandA), List.of());
        var brand = brandPartnerRepository.findById(brandA).get();
        brand.setStatus(BrandStatus.SUSPENDED);
        brandPartnerRepository.save(brand);

        assertThat(content(get("/articles?brandSlug=alpha", null))).isEmpty();
        assertThat(content(get("/articles?brandSlug=gibt-es-nicht", null))).isEmpty();
    }

    @Test
    void publicDetail_returnsFaqsBrandsProducts() {
        publish("Alpha Story", List.of(brandA), List.of(product2, product1));

        var resp = get("/articles/alpha-story", null);

        assertThat(resp.getStatusCode()).isEqualTo(HttpStatus.OK);
        Map<String, Object> body = resp.getBody();
        assertThat(body.get("bodyMarkdown")).isEqualTo("# Text");
        assertThat(body.get("productIds")).isEqualTo(List.of((int) product2, (int) product1));
        @SuppressWarnings("unchecked") List<Map<String, Object>> faqs = (List<Map<String, Object>>) body.get("faqs");
        assertThat(faqs).extracting(f -> f.get("question")).containsExactly("q2", "q1");
        @SuppressWarnings("unchecked") List<Map<String, Object>> brands = (List<Map<String, Object>>) body.get("brands");
        assertThat(brands).hasSize(1);
        assertThat(brands.get(0).get("slug")).isEqualTo("alpha");
        assertThat(brands.get(0).get("websiteUrl")).isEqualTo("https://alpha.example");
    }

    @Test
    void publicDetail_hidesInactiveBrand() {
        publish("Alpha Story", List.of(brandA, brandB), List.of());
        var brand = brandPartnerRepository.findById(brandA).get();
        brand.setStatus(BrandStatus.SUSPENDED);
        brandPartnerRepository.save(brand);

        var resp = get("/articles/alpha-story", null);

        assertThat(resp.getStatusCode()).isEqualTo(HttpStatus.OK);
        @SuppressWarnings("unchecked") List<Map<String, Object>> brands = (List<Map<String, Object>>) resp.getBody().get("brands");
        assertThat(brands).extracting(b -> b.get("slug")).containsExactly("beta");
    }

    @Test
    void publicDetail_hidesInvisibleProduct() {
        publish("Alpha Story", List.of(brandA), List.of(product1, product2));
        var p = productRepository.findById(product1).get();
        p.setStatus(ProductStatus.SUSPENDED);
        productRepository.save(p);

        var resp = get("/articles/alpha-story", null);

        assertThat(resp.getBody().get("productIds")).isEqualTo(List.of((int) product2));
    }

    @Test
    void publicDetail_hidesTheProductOfASuspendedBrand() {
        BrandFixture gone = seedBrand("Gone", "gone", "20.00");
        long goneProduct = productOf(seedListing(gone.brand(), gone.user(), "49.95", 5));
        publish("Alpha Story", List.of(brandA), List.of(goneProduct, product1));
        assertThat(get("/articles/alpha-story", null).getBody().get("productIds"))
                .isEqualTo(List.of((int) goneProduct, (int) product1));

        jdbc.update("UPDATE brand_partners SET status = 'SUSPENDED' WHERE id = ?", gone.brand().getId());

        assertThat(get("/articles/alpha-story", null).getBody().get("productIds")).isEqualTo(List.of((int) product1));
    }

    @Test
    void publicDetail_draftIs404() {
        admin(HttpMethod.POST, "/admin/articles", Map.of("title", "Entwurf"));

        assertThat(get("/articles/entwurf", null).getStatusCode()).isEqualTo(HttpStatus.NOT_FOUND);
    }

    @Test
    void publicDetail_unpublishedIs404() {
        long id = publish("Wieder weg", List.of(), List.of());
        admin(HttpMethod.POST, "/admin/articles/" + id + "/unpublish", null);

        assertThat(get("/articles/wieder-weg", null).getStatusCode()).isEqualTo(HttpStatus.NOT_FOUND);
    }

    @Test
    void sitemap_listsPublishedSlugsWithUpdatedAt() {
        publish("Sichtbar", List.of(), List.of());
        admin(HttpMethod.POST, "/admin/articles", Map.of("title", "Versteckt"));

        var resp = getList("/articles/sitemap");

        assertThat(resp.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(resp.getBody()).extracting(e -> e.get("slug")).containsExactly("sichtbar");
        assertThat(resp.getBody().get(0).get("updatedAt")).isNotNull();
    }

    @Test
    void publicDetail_survivesHoleLeftByDeletedBrand() {
        long id = publish("Loch Story", List.of(brandA, brandB), List.of());
        jdbc.update("DELETE FROM article_brands WHERE article_id = ? AND position = 0", id);

        var resp = get("/articles/loch-story", null);

        assertThat(resp.getStatusCode()).isEqualTo(HttpStatus.OK);
        @SuppressWarnings("unchecked") List<Map<String, Object>> brands = (List<Map<String, Object>>) resp.getBody().get("brands");
        assertThat(brands).extracting(b -> b.get("slug")).containsExactly("beta");
        assertThat(content(get("/articles", null))).hasSize(1);
    }
}
