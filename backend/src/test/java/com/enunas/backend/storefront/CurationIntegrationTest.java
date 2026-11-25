package com.enunas.backend.storefront;

import com.enunas.backend.discount.integration.AbstractDiscountIntegrationTest;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.core.ParameterizedTypeReference;
import org.springframework.http.HttpEntity;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;

import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

class CurationIntegrationTest extends AbstractDiscountIntegrationTest {

    private static final String ADMIN_URL = "/admin/storefront/curation";
    private static final List<String> SEGMENTS = List.of("streetwear", "cultural", "athleisure", "experimental", "star");

    @org.springframework.beans.factory.annotation.Autowired private com.enunas.backend.product.ProductService productService;

    private String adminToken;
    private long a, b, c;

    @BeforeEach
    void seed() {
        seedAdmin();
        adminToken = login("admin@it.local", "Admin123!");
        BrandFixture f = seedBrand("Curated", "curated", "20.00");
        a = productOf(seedListing(f.brand(), f.user(), "29.95", 5));
        b = productOf(seedListing(f.brand(), f.user(), "29.95", 5));
        c = productOf(seedListing(f.brand(), f.user(), "29.95", 5));
    }

    private long productOf(long listingId) {
        return productListingRepository.findById(listingId).get().getProduct().getId();
    }

    private ResponseEntity<Map<String, Object>> put(String token, Object body) {
        HttpHeaders h = token == null ? new HttpHeaders() : auth(token);
        h.setContentType(org.springframework.http.MediaType.APPLICATION_JSON);
        return rest.exchange(ADMIN_URL, HttpMethod.PUT, new HttpEntity<>(body, h),
                new ParameterizedTypeReference<>() {});
    }

    private ResponseEntity<Map<String, Object>> get(String url, String token) {
        return rest.exchange(url, HttpMethod.GET, new HttpEntity<>(token == null ? new HttpHeaders() : auth(token)),
                new ParameterizedTypeReference<>() {});
    }

    private static List<String> ids(long... ids) {
        return java.util.Arrays.stream(ids).mapToObj(String::valueOf).toList();
    }

    @Test
    void put_preservesOrderAndDedupes() {
        var resp = put(adminToken, Map.of("trendy", List.of(String.valueOf(c), String.valueOf(a), String.valueOf(c), String.valueOf(b))));
        assertThat(resp.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(resp.getBody().get("trendy")).isEqualTo(ids(c, a, b));

        var admin = get(ADMIN_URL, adminToken).getBody();
        assertThat(admin.get("trendy")).isEqualTo(ids(c, a, b));
        assertThat(admin.get("drops")).isEqualTo(List.of());
        @SuppressWarnings("unchecked") Map<String, Object> recs = (Map<String, Object>) admin.get("recommendations");
        assertThat(recs.keySet()).containsExactlyInAnyOrderElementsOf(SEGMENTS);
        assertThat(recs.values()).allSatisfy(v -> assertThat(v).isEqualTo(List.of()));
    }

    @Test
    void put_savesRecommendationsPerSegment() {
        put(adminToken, Map.of("recommendations", Map.of("star", ids(b, a))));
        @SuppressWarnings("unchecked") Map<String, Object> recs =
                (Map<String, Object>) get(ADMIN_URL, adminToken).getBody().get("recommendations");
        assertThat(recs.get("star")).isEqualTo(ids(b, a));
        assertThat(recs.get("streetwear")).isEqualTo(List.of());
    }

    @Test
    void put_unknownProductId_400_andPriorStateKept() {
        put(adminToken, Map.of("trendy", ids(a)));
        assertThat(put(adminToken, Map.of("trendy", List.of("999999"))).getStatusCode()).isEqualTo(HttpStatus.BAD_REQUEST);
        assertThat(get(ADMIN_URL, adminToken).getBody().get("trendy")).isEqualTo(ids(a));
    }

    @Test
    void put_unknownSegmentKey_400() {
        assertThat(put(adminToken, Map.of("recommendations", Map.of("streetwar", ids(a)))).getStatusCode())
                .isEqualTo(HttpStatus.BAD_REQUEST);
    }

    @Test
    void put_unknownTopLevelKey_400() {
        assertThat(put(adminToken, Map.of("trendyy", List.of())).getStatusCode()).isEqualTo(HttpStatus.BAD_REQUEST);
    }

    @Test
    void put_nonNumericId_400() {
        assertThat(put(adminToken, Map.of("trendy", List.of("abc"))).getStatusCode()).isEqualTo(HttpStatus.BAD_REQUEST);
    }

    @Test
    void put_asCustomer_403_andAnonymous_401() {
        seedCustomer();
        assertThat(put(login("customer@it.local", "Customer123!"), Map.of()).getStatusCode()).isEqualTo(HttpStatus.FORBIDDEN);
        assertThat(put(null, Map.of()).getStatusCode()).isEqualTo(HttpStatus.UNAUTHORIZED);
    }

    @Test
    void missingLists_areEmptyNotNull() {
        put(adminToken, Map.of("trendy", ids(a)));
        assertThat(put(adminToken, Map.of()).getStatusCode()).isEqualTo(HttpStatus.OK);
        var body = get(ADMIN_URL, adminToken).getBody();
        assertThat(body.get("trendy")).isEqualTo(List.of());
        assertThat(body.get("drops")).isEqualTo(List.of());
    }

    @Test
    void publicGet_hidesNonVisible() {
        put(adminToken, Map.of("trendy", ids(a, b)));
        jdbc.update("UPDATE products SET status = 'SUSPENDED' WHERE id = ?", b);
        var pub = get("/storefront/curation", null);
        assertThat(pub.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(pub.getBody().get("trendy")).isEqualTo(ids(a));
        assertThat(get(ADMIN_URL, adminToken).getBody().get("trendy")).isEqualTo(ids(a, b));
    }

    @Test
    void staleSectionKey_isIgnored_notA500() {
        put(adminToken, Map.of("trendy", ids(a)));
        jdbc.update("INSERT INTO storefront_curation_items (section, position, product_id) VALUES ('recommendations:retired', 0, ?)", b);
        var pub = get("/storefront/curation", null);
        assertThat(pub.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(pub.getBody().get("trendy")).isEqualTo(ids(a));
        var admin = get(ADMIN_URL, adminToken);
        assertThat(admin.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(((Map<?, ?>) admin.getBody().get("recommendations")).containsKey("retired")).isFalse();
    }

    @Test
    void deletedProduct_dropsOut_andAdminCanSaveAgain() {
        put(adminToken, Map.of("trendy", ids(a, b)));
        productListingRepository.deleteAll(productListingRepository.findAll().stream()
                .filter(l -> l.getProduct().getId() == b).toList());
        productService.purgeProduct(productRepository.findById(b).get()); // FK cascade clears the curation row
        var admin = get(ADMIN_URL, adminToken).getBody();
        assertThat(admin.get("trendy")).isEqualTo(ids(a));
        assertThat(put(adminToken, admin).getStatusCode()).isEqualTo(HttpStatus.OK);
    }

    @org.springframework.beans.factory.annotation.Autowired private CurationService curationService;
    @org.springframework.beans.factory.annotation.Autowired private CurationItemRepository itemRepository;
    @org.springframework.beans.factory.annotation.Autowired private jakarta.persistence.EntityManagerFactory emf;
    @org.springframework.beans.factory.annotation.Autowired private org.springframework.transaction.PlatformTransactionManager txManager;

    private long statementsFor(Runnable work) {
        var stats = emf.unwrap(org.hibernate.SessionFactory.class).getStatistics();
        stats.setStatisticsEnabled(true);
        stats.clear();
        work.run();
        return stats.getPrepareStatementCount();
    }

    private static com.enunas.backend.storefront.dto.CurationData curation(List<String> trendy, List<String> drops,
                                                                          Map<String, List<String>> recs) {
        return new com.enunas.backend.storefront.dto.CurationData(trendy, drops, recs);
    }

    @Test
    void publicRead_needsOnlyTheListAndOneVisibilityQuery() {
        put(adminToken, Map.of("trendy", ids(a, b, c)));
        assertThat(statementsFor(() -> curationService.getPublic())).isEqualTo(2);
    }

    @Test
    void publicRead_nothingCurated_isEmpty() {
        var pub = curationService.getPublic();
        assertThat(pub.trendy()).isEmpty();
        assertThat(pub.recommendations().get("star")).isEmpty();
    }

    @Test
    void save_costsOneStatementPerAddedRow() {
        var oneRow = curation(ids(a), null, null);
        var threeRows = curation(ids(a), ids(a), Map.of("star", ids(a)));
        curationService.replace(oneRow);
        long one = statementsFor(() -> curationService.replace(oneRow));
        long three = statementsFor(() -> curationService.replace(threeRows));
        assertThat(three - one).isEqualTo(2); // two more inserts, no per-row lookups
    }

    @Test
    void twoAdminsSavingOverExistingLists_bothSucceed() throws Exception {
        curationService.replace(curation(ids(a, b), null, null));
        saveTwiceAtOnce();
    }

    @Test
    void twoAdminsSavingTheFirstEverLists_bothSucceed() throws Exception {
        saveTwiceAtOnce();
    }

    private void saveTwiceAtOnce() throws Exception {
        var data = curation(ids(a, b), null, null);
        var tx = new org.springframework.transaction.support.TransactionTemplate(txManager);
        var firstWritten = new java.util.concurrent.CountDownLatch(1);
        var release = new java.util.concurrent.CountDownLatch(1);
        var pool = java.util.concurrent.Executors.newFixedThreadPool(2);
        try {
            var first = pool.submit(() -> tx.executeWithoutResult(s -> {
                curationService.replace(data);
                itemRepository.flush();
                firstWritten.countDown();
                try {
                    release.await(30, java.util.concurrent.TimeUnit.SECONDS);
                } catch (InterruptedException e) {
                    throw new IllegalStateException(e);
                }
            }));
            assertThat(firstWritten.await(30, java.util.concurrent.TimeUnit.SECONDS)).isTrue();
            var second = pool.submit(() -> { curationService.replace(data); });
            Thread.sleep(1500); // let the second save run into the first, still uncommitted one
            release.countDown();
            first.get(30, java.util.concurrent.TimeUnit.SECONDS);
            second.get(30, java.util.concurrent.TimeUnit.SECONDS);
        } finally {
            release.countDown();
            pool.shutdownNow();
        }
        assertThat(curationService.get().trendy()).isEqualTo(ids(a, b));
    }
}
