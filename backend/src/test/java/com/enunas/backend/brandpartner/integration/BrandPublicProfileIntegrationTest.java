package com.enunas.backend.brandpartner.integration;

import com.enunas.backend.brandpartner.BrandPartner;
import com.enunas.backend.brandpartner.BrandStatus;
import com.enunas.backend.discount.integration.AbstractDiscountIntegrationTest;
import com.enunas.backend.user.Role;
import com.enunas.backend.user.User;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpEntity;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;

import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * {@code GET /brands/{id}/public-profile} used to not exist: the only by-ID brand lookup was
 * {@code GET /brandpartner/{id}}, locked to {@code BRAND_PARTNER}/{@code ADMIN} at the security
 * filter chain, so an anonymous storefront visitor got 401 with no public path to a brand's
 * profile at all. This endpoint fills that gap with its own narrow, storefront-safe DTO.
 */
class BrandPublicProfileIntegrationTest extends AbstractDiscountIntegrationTest {

    @Test
    void activeBrand_publicProfileIsReachableAnonymously() {
        long brandId = seedActiveBrand().getId();

        @SuppressWarnings("unchecked")
        ResponseEntity<Map> response =
                rest.getForEntity("/brands/{id}/public-profile", Map.class, brandId);

        assertThat(response.getStatusCode()).isEqualTo(HttpStatus.OK);
        Map<String, Object> body = response.getBody();
        assertThat(((Number) body.get("id")).longValue()).isEqualTo(brandId);
        assertThat(body.get("brandName")).isEqualTo("Alpha");
        assertThat(body.get("slug")).isEqualTo("alpha");
    }

    @Test
    void activeBrand_publicProfileNeverExposesSensitiveFields() {
        long brandId = seedActiveBrand().getId();

        @SuppressWarnings("unchecked")
        ResponseEntity<Map> response =
                rest.getForEntity("/brands/{id}/public-profile", Map.class, brandId);

        Map<String, Object> body = response.getBody();
        assertThat(body).doesNotContainKeys(
                "vatId", "taxNumber", "legalName", "contactEmail", "userEmail", "userId",
                "addressStreet", "addressPostalCode", "addressCity", "addressCountry",
                "returnStreet", "returnPostalCode", "returnCity", "returnCountry",
                "returnRecipient", "returnInstructions", "effectiveReturnAddress",
                "approved", "status");
    }

    /** A brand still in onboarding must not be reachable by ID — same as if it didn't exist. */
    @Test
    void pendingReviewBrand_publicProfileIsNotFound() {
        User u = seedUser("pending@it.local", "Brand123!", Role.BRAND_PARTNER);
        BrandPartner brand = brandPartnerRepository.save(
                BrandPartner.builder().user(u).brandName("Pending Co").slug("pending-co").build());
        assertThat(brand.getStatus()).isEqualTo(BrandStatus.PENDING_REVIEW);

        ResponseEntity<String> response =
                rest.getForEntity("/brands/{id}/public-profile", String.class, brand.getId());

        assertThat(response.getStatusCode()).isEqualTo(HttpStatus.NOT_FOUND);
    }

    @Test
    void nonexistentBrand_publicProfileIsNotFound() {
        ResponseEntity<String> response =
                rest.getForEntity("/brands/{id}/public-profile", String.class, 999_999L);

        assertThat(response.getStatusCode()).isEqualTo(HttpStatus.NOT_FOUND);
    }

    /** Slug-keyed twin for SEO-friendly /marken/{slug} storefront URLs. */
    @Test
    void activeBrand_publicProfileBySlugIsReachableAnonymously() {
        long brandId = seedActiveBrand().getId();

        @SuppressWarnings("unchecked")
        ResponseEntity<Map> response =
                rest.getForEntity("/brands/slug/{slug}/public-profile", Map.class, "alpha");

        assertThat(response.getStatusCode()).isEqualTo(HttpStatus.OK);
        Map<String, Object> body = response.getBody();
        assertThat(((Number) body.get("id")).longValue()).isEqualTo(brandId);
        assertThat(body.get("brandName")).isEqualTo("Alpha");
        assertThat(body.get("slug")).isEqualTo("alpha");
        assertThat(body).containsEntry("logoUrl", null).containsEntry("heroImageUrl", null);
    }

    @Test
    void activeBrand_publicProfileBySlugNeverExposesSensitiveFields() {
        seedActiveBrand();

        @SuppressWarnings("unchecked")
        ResponseEntity<Map> response =
                rest.getForEntity("/brands/slug/{slug}/public-profile", Map.class, "alpha");

        assertThat(response.getBody()).doesNotContainKeys(
                "vatId", "taxNumber", "legalName", "contactEmail", "userEmail", "userId",
                "addressStreet", "addressPostalCode", "addressCity", "addressCountry",
                "returnStreet", "returnPostalCode", "returnCity", "returnCountry",
                "returnRecipient", "returnInstructions", "effectiveReturnAddress",
                "approved", "status");
    }

    @Test
    void pendingReviewBrand_publicProfileBySlugIsNotFound() {
        User u = seedUser("pending-slug@it.local", "Brand123!", Role.BRAND_PARTNER);
        brandPartnerRepository.save(
                BrandPartner.builder().user(u).brandName("Pending Co").slug("pending-co").build());

        ResponseEntity<String> response =
                rest.getForEntity("/brands/slug/{slug}/public-profile", String.class, "pending-co");

        assertThat(response.getStatusCode()).isEqualTo(HttpStatus.NOT_FOUND);
    }

    @Test
    void unknownSlug_publicProfileIsNotFound() {
        ResponseEntity<String> response = rest.getForEntity(
                "/brands/slug/{slug}/public-profile", String.class, "does-not-exist");

        assertThat(response.getStatusCode()).isEqualTo(HttpStatus.NOT_FOUND);
    }

    /** The delivery days a brand sets drive the expected arrival date on its product pages. */
    @SuppressWarnings("unchecked")
    @Test
    void deliveryDaysSetByTheBrand_reachItsOwnProfileAndThePublicOne() {
        BrandPartner brand = seedActiveBrand();
        HttpHeaders headers = auth(login(brand.getUser().getEmail(), "Brand123!"));
        assertThat(publicShipping(brand).get("deliveryDays")).isNull();

        ResponseEntity<Map> saved = rest.exchange("/brandpartner/me", HttpMethod.PATCH,
                new HttpEntity<>(Map.of("avgShippingDays", 5), headers), Map.class);

        assertThat(saved.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(deliveryDays(saved.getBody())).isEqualTo(5);
        assertThat(deliveryDays(rest.exchange("/brandpartner/me", HttpMethod.GET,
                new HttpEntity<>(headers), Map.class).getBody())).isEqualTo(5);
        assertThat(publicShipping(brand).get("deliveryDays")).isEqualTo(5);

        for (int days : new int[] {0, 61}) {
            assertThat(rest.exchange("/brandpartner/me", HttpMethod.PATCH,
                    new HttpEntity<>(Map.of("avgShippingDays", days), headers), String.class).getStatusCode())
                    .as("days=%s", days).isEqualTo(HttpStatus.BAD_REQUEST);
        }
    }

    private static Object deliveryDays(Map<?, ?> ownProfile) {
        return ((Map<?, ?>) ownProfile.get("shippingProfile")).get("avgShippingDays");
    }

    @SuppressWarnings("unchecked")
    private Map<String, Object> publicShipping(BrandPartner brand) {
        return (Map<String, Object>) rest.getForObject("/brands/{id}/public-profile", Map.class, brand.getId())
                .get("shipping");
    }

    /** Regression guard: the original bug report — the authenticated-only lookup is untouched. */
    @Test
    void oldFullProfileEndpoint_stillRejectsAnonymousCallers() {
        long brandId = seedActiveBrand().getId();

        ResponseEntity<String> response =
                rest.getForEntity("/brandpartner/{id}", String.class, brandId);

        assertThat(response.getStatusCode()).isEqualTo(HttpStatus.UNAUTHORIZED);
    }

    private BrandPartner seedActiveBrand() {
        return seedBrand("Alpha", "alpha", "0.15").brand();
    }
}
