package com.enunas.backend.article;

import com.enunas.backend.discount.integration.AbstractDiscountIntegrationTest;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.core.ParameterizedTypeReference;
import org.springframework.http.HttpEntity;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;

import java.util.HashMap;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

class AdminArticleIntegrationTest extends AbstractDiscountIntegrationTest {

    private static final String URL = "/admin/articles";

    private String adminToken;
    private long brand1, brand2, product1, product2;

    @BeforeEach
    void seed() {
        jdbc.update("DELETE FROM articles"); // slugs are unique across tests in the shared DB
        seedAdmin();
        adminToken = login("admin@it.local", "Admin123!");
        BrandFixture f1 = seedBrand("Alpha", "alpha", "20.00");
        BrandFixture f2 = seedBrand("Beta", "beta", "20.00");
        brand1 = f1.brand().getId();
        brand2 = f2.brand().getId();
        product1 = productListingRepository.findById(seedListing(f1.brand(), f1.user(), "29.95", 5))
                .get().getProduct().getId();
        product2 = productListingRepository.findById(seedListing(f1.brand(), f1.user(), "39.95", 5))
                .get().getProduct().getId();
    }

    private ResponseEntity<Map<String, Object>> call(HttpMethod method, String url, String token, Object body) {
        HttpHeaders h = token == null ? new HttpHeaders() : auth(token);
        h.setContentType(MediaType.APPLICATION_JSON);
        return rest.exchange(url, method, new HttpEntity<>(body, h), new ParameterizedTypeReference<>() {});
    }

    private Map<String, Object> create(String title) {
        var resp = call(HttpMethod.POST, URL, adminToken, Map.of("title", title));
        assertThat(resp.getStatusCode()).isEqualTo(HttpStatus.CREATED);
        return resp.getBody();
    }

    private Map<String, Object> fullBody(Map<String, Object> current, Map<String, Object> overrides) {
        Map<String, Object> body = new HashMap<>();
        body.put("title", current.get("title"));
        body.putAll(overrides);
        return body;
    }

    @Test
    void create_generatesSlugAndDraft() {
        Map<String, Object> a = create("Was ist Streetwear?");

        assertThat(a.get("slug")).isEqualTo("was-ist-streetwear");
        assertThat(a.get("status")).isEqualTo("DRAFT");
        assertThat(a.get("authorName")).isEqualTo("Enunas Redaktion");
    }

    @Test
    void create_dedupesSlug() {
        create("Was ist Streetwear?");

        assertThat(create("Was ist Streetwear?").get("slug")).isEqualTo("was-ist-streetwear-2");
    }

    @Test
    void put_replacesFaqsBrandsProductsInOrder() {
        Map<String, Object> a = create("Story");
        Map<String, Object> body = fullBody(a, Map.of(
                "summary", "s", "bodyMarkdown", "# b",
                "faqs", List.of(Map.of("question", "q2", "answer", "a2"), Map.of("question", "q1", "answer", "a1")),
                "brandIds", List.of(brand2, brand1, brand2),
                "productIds", List.of(product1)));

        var put = call(HttpMethod.PUT, URL + "/" + a.get("id"), adminToken, body);
        assertThat(put.getStatusCode()).isEqualTo(HttpStatus.OK);

        Map<String, Object> got = call(HttpMethod.GET, URL + "/" + a.get("id"), adminToken, null).getBody();
        @SuppressWarnings("unchecked") List<Map<String, Object>> faqs = (List<Map<String, Object>>) got.get("faqs");
        assertThat(faqs).extracting(f -> f.get("question")).containsExactly("q2", "q1");
        assertThat(got.get("brandIds")).isEqualTo(List.of((int) brand2, (int) brand1));
        assertThat(got.get("productIds")).isEqualTo(List.of((int) product1));
    }

    @Test
    void put_unknownBrandId_400() {
        Map<String, Object> a = create("Story");

        var put = call(HttpMethod.PUT, URL + "/" + a.get("id"), adminToken,
                fullBody(a, Map.of("brandIds", List.of(999999))));

        assertThat(put.getStatusCode()).isEqualTo(HttpStatus.BAD_REQUEST);
    }

    @Test
    void put_takenSlug_409() {
        create("Erster");
        Map<String, Object> second = create("Zweiter");

        var put = call(HttpMethod.PUT, URL + "/" + second.get("id"), adminToken,
                fullBody(second, Map.of("slug", "erster")));

        assertThat(put.getStatusCode()).isEqualTo(HttpStatus.CONFLICT);
    }

    @Test
    void nonAdmin_403() {
        seedCustomer();
        String customerToken = login("customer@it.local", "Customer123!");

        assertThat(call(HttpMethod.GET, URL, customerToken, null).getStatusCode()).isEqualTo(HttpStatus.FORBIDDEN);
    }

    @Test
    void delete_then404() {
        Map<String, Object> a = create("Weg damit");

        var del = call(HttpMethod.DELETE, URL + "/" + a.get("id"), adminToken, null);
        assertThat(del.getStatusCode()).isEqualTo(HttpStatus.NO_CONTENT);
        assertThat(call(HttpMethod.GET, URL + "/" + a.get("id"), adminToken, null).getStatusCode())
                .isEqualTo(HttpStatus.NOT_FOUND);
    }

    private Map<String, Object> writeable(Map<String, Object> a) {
        return fullBody(a, Map.of("summary", "Kurz", "bodyMarkdown", "# Text"));
    }

    @Test
    void publish_requiresSummaryAndBody() {
        Map<String, Object> a = create("Nur Titel");

        var resp = call(HttpMethod.POST, URL + "/" + a.get("id") + "/publish", adminToken, null);

        assertThat(resp.getStatusCode()).isEqualTo(HttpStatus.BAD_REQUEST);
    }

    @Test
    void publish_setsDates() {
        Map<String, Object> a = create("Fertig");
        call(HttpMethod.PUT, URL + "/" + a.get("id"), adminToken, writeable(a));

        var resp = call(HttpMethod.POST, URL + "/" + a.get("id") + "/publish", adminToken, null);

        assertThat(resp.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(resp.getBody().get("status")).isEqualTo("PUBLISHED");
        assertThat(resp.getBody().get("publishedAt")).isNotNull();
        assertThat(resp.getBody().get("firstPublishedAt")).isNotNull();
    }

    @Test
    void put_slugLockedAfterFirstPublish() {
        Map<String, Object> a = create("Gesperrt");
        String url = URL + "/" + a.get("id");
        call(HttpMethod.PUT, url, adminToken, writeable(a));
        call(HttpMethod.POST, url + "/publish", adminToken, null);
        call(HttpMethod.POST, url + "/unpublish", adminToken, null);

        var changed = call(HttpMethod.PUT, url, adminToken, fullBody(a, Map.of("slug", "neuer-slug")));
        var same = call(HttpMethod.PUT, url, adminToken, fullBody(a, Map.of("slug", "gesperrt")));

        assertThat(changed.getStatusCode()).isEqualTo(HttpStatus.CONFLICT);
        assertThat(same.getStatusCode()).isEqualTo(HttpStatus.OK);
    }

    @Test
    void put_draftSlugEditable() {
        Map<String, Object> a = create("Entwurf");

        var put = call(HttpMethod.PUT, URL + "/" + a.get("id"), adminToken, fullBody(a, Map.of("slug", "neuer-slug")));

        assertThat(put.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(put.getBody().get("slug")).isEqualTo("neuer-slug");
    }

    @Test
    void unpublish_backToDraft_keepsFirstPublishedAt() {
        Map<String, Object> a = create("Zurueck");
        String url = URL + "/" + a.get("id");
        call(HttpMethod.PUT, url, adminToken, writeable(a));
        call(HttpMethod.POST, url + "/publish", adminToken, null);

        var resp = call(HttpMethod.POST, url + "/unpublish", adminToken, null);

        assertThat(resp.getBody().get("status")).isEqualTo("DRAFT");
        assertThat(resp.getBody().get("firstPublishedAt")).isNotNull();
    }

    @Test
    void create_sitemapSlugIsReserved() {
        assertThat(create("Sitemap").get("slug")).isEqualTo("sitemap-2");

        var explicit = call(HttpMethod.POST, URL, adminToken, Map.of("title", "X", "slug", "sitemap"));
        assertThat(explicit.getStatusCode()).isEqualTo(HttpStatus.CONFLICT);
    }

    @Test
    void put_reorderingAndRemovingLinksSucceeds() {
        Map<String, Object> a = create("Links");
        String url = URL + "/" + a.get("id");
        call(HttpMethod.PUT, url, adminToken, fullBody(a, Map.of(
                "brandIds", List.of(brand1, brand2), "productIds", List.of(product1, product2))));

        var swapped = call(HttpMethod.PUT, url, adminToken, fullBody(a, Map.of(
                "brandIds", List.of(brand2, brand1), "productIds", List.of(product2, product1))));
        assertThat(swapped.getStatusCode()).isEqualTo(HttpStatus.OK);

        var removedFirst = call(HttpMethod.PUT, url, adminToken, fullBody(a, Map.of(
                "brandIds", List.of(brand1), "productIds", List.of(product1))));
        assertThat(removedFirst.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(removedFirst.getBody().get("brandIds")).isEqualTo(List.of((int) brand1));
        assertThat(removedFirst.getBody().get("productIds")).isEqualTo(List.of((int) product1));
    }

    @Test
    void list_survivesHoleLeftByDeletedProduct() {
        Map<String, Object> a = create("Loch");
        call(HttpMethod.PUT, URL + "/" + a.get("id"), adminToken, fullBody(a, Map.of(
                "productIds", List.of(product1, product2))));
        // What ON DELETE CASCADE leaves behind when a linked product is deleted: a gap in position.
        jdbc.update("DELETE FROM article_products WHERE article_id = ? AND position = 0", a.get("id"));

        var list = call(HttpMethod.GET, URL + "/" + a.get("id"), adminToken, null);

        assertThat(list.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(list.getBody().get("productIds")).isEqualTo(List.of((int) product2));
    }

    @Test
    void create_longTitle_slugFitsColumn() {
        String title = "wort ".repeat(40).strip(); // 199 chars -> raw slug of 199

        Map<String, Object> a = create(title);

        assertThat(((String) a.get("slug")).length()).isLessThanOrEqualTo(160);
        assertThat((String) a.get("slug")).doesNotEndWith("-");
    }

    @Test
    void create_edgePunctuation_slugHasNoEdgeHyphens() {
        assertThat(create("?Hallo Welt -").get("slug")).isEqualTo("hallo-welt");
    }

    @Test
    void put_samePublishedSlugWithSpaces_isNotAChange() {
        Map<String, Object> a = create("Fixiert");
        String url = URL + "/" + a.get("id");
        call(HttpMethod.PUT, url, adminToken, fullBody(a, Map.of("summary", "s", "bodyMarkdown", "b")));
        call(HttpMethod.POST, url + "/publish", adminToken, null);

        var put = call(HttpMethod.PUT, url, adminToken, fullBody(a, Map.of("slug", " fixiert ")));

        assertThat(put.getStatusCode()).isEqualTo(HttpStatus.OK);
    }

    @Test
    void put_nullListEntries_400() {
        Map<String, Object> a = create("Null");
        String url = URL + "/" + a.get("id");

        assertThat(call(HttpMethod.PUT, url, adminToken, fullBody(a, Map.of("brandIds", java.util.Arrays.asList((Long) null))))
                .getStatusCode()).isEqualTo(HttpStatus.BAD_REQUEST);
        assertThat(call(HttpMethod.PUT, url, adminToken, fullBody(a, Map.of("faqs", java.util.Arrays.asList((Object) null))))
                .getStatusCode()).isEqualTo(HttpStatus.BAD_REQUEST);
    }
}
