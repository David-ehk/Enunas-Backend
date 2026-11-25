package com.enunas.backend.storefront;

import com.enunas.backend.discount.integration.AbstractDiscountIntegrationTest;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.core.ParameterizedTypeReference;
import org.springframework.http.HttpEntity;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpMethod;
import org.springframework.http.ResponseEntity;

import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

class RecommendationIntegrationTest extends AbstractDiscountIntegrationTest {

    private BrandFixture f;
    private String adminToken;

    @BeforeEach
    void seed() {
        seedAdmin();
        seedCustomer();
        adminToken = login("admin@it.local", "Admin123!");
        f = seedBrand("Recs", "recs", "0.15");
    }

    private long listing() {
        return seedListing(f.brand(), f.user(), "29.95", 5);
    }

    private long productOf(long listingId) {
        return productListingRepository.findById(listingId).get().getProduct().getId();
    }

    private long product(String category) {
        long id = productOf(listing());
        if (category != null) {
            jdbc.update("INSERT INTO product_catalogue_categories (product_id, category) VALUES (?, ?)", id, category);
        }
        return id;
    }

    private void curate(Map<String, List<String>> recs) {
        HttpHeaders h = auth(adminToken);
        rest.exchange("/admin/storefront/curation", HttpMethod.PUT,
                new HttpEntity<>(Map.of("recommendations", recs), h), Map.class);
    }

    private static List<String> ids(long... ids) {
        return java.util.Arrays.stream(ids).mapToObj(String::valueOf).toList();
    }

    private ResponseEntity<Map<String, Object>> get(String query, String token) {
        return rest.exchange("/storefront/recommendations" + query, HttpMethod.GET,
                new HttpEntity<>(token == null ? new HttpHeaders() : auth(token)),
                new ParameterizedTypeReference<>() {});
    }

    @SuppressWarnings("unchecked")
    private static List<Map<String, Object>> products(ResponseEntity<Map<String, Object>> r) {
        return (List<Map<String, Object>>) r.getBody().get("products");
    }

    private static List<String> productIds(ResponseEntity<Map<String, Object>> r) {
        return products(r).stream().map(p -> String.valueOf(p.get("id"))).toList();
    }

    private void buy(long listingId) {
        String token = login("customer@it.local", "Customer123!");
        confirmPaid(orderId(postOrder(token, null, List.of(item(listingId, 1)))));
    }

    @Test
    void anonymous_usesFirstNonEmptyPoolInPriorityOrder() {
        long a = product(null), b = product(null), c = product(null);
        curate(Map.of("streetwear", ids(a, b), "cultural", ids(c)));
        var r = get("", null);
        assertThat(r.getBody().get("personalized")).isEqualTo(false);
        assertThat(r.getBody().get("primarySegment")).isEqualTo("streetwear");
        assertThat(productIds(r)).startsWith(String.valueOf(a), String.valueOf(b));
        assertThat(products(r).get(0)).containsKeys("id", "name", "price", "catalogueCategory");
    }

    @Test
    void customer_personalizedFromPurchases() {
        long pl = listing();
        long p = productOf(pl);
        jdbc.update("INSERT INTO product_catalogue_categories (product_id, category) VALUES (?, ?)", p, "CULTURAL");
        long c1 = product("CULTURAL"), c2 = product("CULTURAL"), s1 = product("STREETWEAR");
        curate(Map.of("cultural", ids(p, c1, c2), "streetwear", ids(s1)));
        buy(pl);
        var r = get("", login("customer@it.local", "Customer123!"));
        assertThat(r.getBody().get("personalized")).isEqualTo(true);
        assertThat(r.getBody().get("primarySegment")).isEqualTo("cultural");
        assertThat(productIds(r)).doesNotContain(String.valueOf(p));
        assertThat(productIds(r).indexOf(String.valueOf(c1))).isLessThan(productIds(r).indexOf(String.valueOf(s1)));
        assertThat(r.getHeaders().getCacheControl()).contains("private");
    }

    @Test
    void excludesExcludeProductId_everywhere() {
        long x = product(null), y = product(null);
        curate(Map.of("streetwear", ids(x, y)));
        assertThat(productIds(get("?excludeProductId=" + x, null))).doesNotContain(String.valueOf(x)).contains(String.valueOf(y));
    }

    @Test
    void nonVisibleCurated_skipped() {
        long hiddenListing = listing();
        long hidden = productOf(hiddenListing), shown = product(null);
        curate(Map.of("streetwear", ids(hidden, shown)));
        jdbc.update("UPDATE listings SET active = false WHERE id = ?", hiddenListing);
        var r = get("", null);
        assertThat(productIds(r)).doesNotContain(String.valueOf(hidden)).contains(String.valueOf(shown));
    }

    @Test
    void backfillsToSize_fromNewest() {
        curate(Map.of());
        long[] p = new long[5];
        for (int i = 0; i < 5; i++) p[i] = product(null);
        var r = get("?size=3", null);
        assertThat(productIds(r)).isEqualTo(ids(p[4], p[3], p[2]));
        assertThat(r.getBody().get("primarySegment")).isNull();
    }

    @Test
    void customerWithOnlyNonClothing_isAnonymousPath() {
        long pl = listing();
        long other = product("STREETWEAR");
        curate(Map.of("streetwear", ids(other)));
        buy(pl);
        var r = get("", login("customer@it.local", "Customer123!"));
        assertThat(r.getBody().get("personalized")).isEqualTo(false);
    }

    @Test
    void adminToken_treatedAsAnonymous() {
        long a = product(null);
        curate(Map.of("streetwear", ids(a)));
        var r = get("", adminToken);
        assertThat(r.getBody().get("personalized")).isEqualTo(false);
        assertThat(productIds(r)).contains(String.valueOf(a));
    }

    @Test
    void sizeClamped() {
        for (int i = 0; i < 30; i++) product(null);
        assertThat(products(get("?size=100", null))).hasSize(24);
    }

    @org.springframework.beans.factory.annotation.Autowired private RecommendationService recommendationService;
    @org.springframework.beans.factory.annotation.Autowired private com.enunas.backend.product.ProductService productService;
    @org.springframework.beans.factory.annotation.Autowired private jakarta.persistence.EntityManagerFactory emf;
    @org.springframework.beans.factory.annotation.Autowired private org.springframework.transaction.PlatformTransactionManager txManager;

    private long statementsFor(Runnable work) {
        var stats = emf.unwrap(org.hibernate.SessionFactory.class).getStatistics();
        stats.setStatisticsEnabled(true);
        stats.clear();
        new org.springframework.transaction.support.TransactionTemplate(txManager).executeWithoutResult(s -> work.run());
        return stats.getPrepareStatementCount();
    }

    @Test
    void withoutCuratedPicks_newestProductsAreLoadedOnlyOnce() {
        for (int i = 0; i < 3; i++) product(null);
        var newestPage = org.springframework.data.domain.PageRequest.of(0, 9,
                org.springframework.data.domain.Sort.by(org.springframework.data.domain.Sort.Direction.DESC, "id"));
        long newestAlone = statementsFor(() -> productService.getActiveProducts(newestPage));
        long recommend = statementsFor(() -> recommendationService.recommend(null, 8, null));
        assertThat(recommend).isEqualTo(newestAlone + 1); // + the curation list read
    }

    @Test
    void curatedAndNewestOverlap_listedOnceWithFullData_curatedFirst() {
        long older = product(null), newer = product(null), newest = product(null);
        curate(Map.of("streetwear", ids(older, newest)));
        var r = get("", null);
        assertThat(productIds(r)).containsExactlyElementsOf(ids(older, newest, newer));
        assertThat(products(r)).allSatisfy(p -> {
            assertThat(p.get("name")).isNotNull();
            assertThat(p.get("price")).isNotNull();
        });
    }

    @Test
    void starIsNeverATaste() {
        long starOnly = listing();
        jdbc.update("INSERT INTO product_catalogue_categories (product_id, category) VALUES (?, 'STAR')", productOf(starOnly));
        buy(starOnly);
        String token = login("customer@it.local", "Customer123!");
        assertThat(get("", token).getBody().get("personalized")).isEqualTo(false);

        long starCultural = listing();
        for (String c : List.of("STAR", "CULTURAL")) {
            jdbc.update("INSERT INTO product_catalogue_categories (product_id, category) VALUES (?, ?)", productOf(starCultural), c);
        }
        buy(starCultural);
        assertThat(get("", token).getBody().get("primarySegment")).isEqualTo("cultural");
    }
}
