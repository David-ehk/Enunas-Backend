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

    // ── cart upsell ──

    private Object cartUpsell(String url, String token) {
        return get(url, token).getBody().get("cartUpsell");
    }

    @Test
    void cartUpsell_savesAndReadsInAdminOrder_dedupedAndUncapped() {
        BrandFixture f = seedBrand("Addons", "addons", "20.00");
        long d = productOf(seedListing(f.brand(), f.user(), "9.95", 5)); // a 4th pick: no cap at 3
        var resp = put(adminToken, Map.of("cartUpsell", ids(c, a, c, d, b)));
        assertThat(resp.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(resp.getBody().get("cartUpsell")).isEqualTo(ids(c, a, d, b));
        assertThat(cartUpsell(ADMIN_URL, adminToken)).isEqualTo(ids(c, a, d, b));
        assertThat(cartUpsell("/storefront/curation", null)).isEqualTo(ids(c, a, d, b));
    }

    @Test
    void cartUpsell_nothingSaved_isEmptyListInEveryResponse() {
        assertThat(cartUpsell("/storefront/curation", null)).isEqualTo(List.of());
        assertThat(cartUpsell(ADMIN_URL, adminToken)).isEqualTo(List.of());
        assertThat(put(adminToken, Map.of()).getBody().get("cartUpsell")).isEqualTo(List.of());
    }

    @Test
    void cartUpsell_hiddenProduct_leftOutOfPublic_keptForAdmin() {
        put(adminToken, Map.of("cartUpsell", ids(a, b, c)));
        jdbc.update("UPDATE products SET status = 'SUSPENDED' WHERE id = ?", b);
        assertThat(cartUpsell("/storefront/curation", null)).isEqualTo(ids(a, c));
        assertThat(cartUpsell(ADMIN_URL, adminToken)).isEqualTo(ids(a, b, c));
    }

    @Test
    void cartUpsell_badIds_400_andPriorStateKept() {
        put(adminToken, Map.of("cartUpsell", ids(a)));
        assertThat(put(adminToken, Map.of("cartUpsell", List.of("999999"))).getStatusCode()).isEqualTo(HttpStatus.BAD_REQUEST);
        assertThat(put(adminToken, Map.of("cartUpsell", List.of("abc"))).getStatusCode()).isEqualTo(HttpStatus.BAD_REQUEST);
        assertThat(cartUpsell(ADMIN_URL, adminToken)).isEqualTo(ids(a));
    }

    @Test
    void cartUpsell_absentFieldKeepsSavedList_otherListsStillReplaced() {
        put(adminToken, Map.of("cartUpsell", ids(c, a), "trendy", ids(a), "drops", ids(b)));

        var resp = put(adminToken, Map.of("trendy", ids(b))); // today's admin frontend

        assertThat(resp.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(resp.getBody().get("cartUpsell")).isEqualTo(ids(c, a));
        assertThat(resp.getBody().get("trendy")).isEqualTo(ids(b));
        assertThat(resp.getBody().get("drops")).isEqualTo(List.of());
        assertThat(get(ADMIN_URL, adminToken).getBody()).isEqualTo(resp.getBody());
    }

    @Test
    void cartUpsell_explicitEmptyListClears() {
        put(adminToken, Map.of("cartUpsell", ids(a, b)));
        assertThat(put(adminToken, Map.of("cartUpsell", List.of())).getBody().get("cartUpsell")).isEqualTo(List.of());
        assertThat(cartUpsell(ADMIN_URL, adminToken)).isEqualTo(List.of());
    }

    @Test
    void cartUpsell_onlyAdminCanWrite() {
        put(adminToken, Map.of("cartUpsell", ids(a)));
        seedCustomer();
        Map<String, Object> change = Map.of("cartUpsell", ids(b));
        assertThat(put(login("customer@it.local", "Customer123!"), change).getStatusCode()).isEqualTo(HttpStatus.FORBIDDEN);
        assertThat(put(null, change).getStatusCode()).isEqualTo(HttpStatus.UNAUTHORIZED);
        assertThat(cartUpsell(ADMIN_URL, adminToken)).isEqualTo(ids(a));
    }

    @Test
    void cartUpsell_doesNotChangeOtherListsOrRecommendations() {
        Map<String, Object> others = new java.util.HashMap<>(Map.of(
                "trendy", ids(a), "drops", ids(b), "recommendations", Map.of("star", ids(a))));
        var before = put(adminToken, others).getBody();
        var recommendedBefore = get("/storefront/recommendations?size=2", null).getBody();

        others.put("cartUpsell", ids(b, c));
        var after = put(adminToken, others).getBody();

        assertThat(after).containsEntry("trendy", before.get("trendy"))
                .containsEntry("drops", before.get("drops"))
                .containsEntry("recommendations", before.get("recommendations"));
        assertThat(get("/storefront/recommendations?size=2", null).getBody()).isEqualTo(recommendedBefore);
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
        return new com.enunas.backend.storefront.dto.CurationData(trendy, drops, recs, null);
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
