package com.enunas.backend.product.productlisting.integration;

import com.enunas.backend.discount.integration.AbstractDiscountIntegrationTest;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpEntity;
import org.springframework.http.HttpMethod;
import org.springframework.http.ResponseEntity;

import java.time.LocalDateTime;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.stream.IntStream;

import static org.assertj.core.api.Assertions.assertThat;

/** Two prices for one variant at the same time would charge the customer whichever the shop finds first. */
class OnePricePerVariantIntegrationTest extends AbstractDiscountIntegrationTest {

    private final LocalDateTime now = LocalDateTime.now().withNano(0);
    private long listing;
    private long product;
    private long variant;
    private String token;

    @BeforeEach
    void seedOnePrice() {
        BrandFixture acme = seedBrand("Acme", "acme", "0.15");
        listing = seedListing(acme.brand(), acme.user(), "100.00", 5);
        product = jdbc.queryForObject("SELECT product_id FROM listings WHERE id = ?", Long.class, listing);
        variant = jdbc.queryForObject("SELECT variant_id FROM listings WHERE id = ?", Long.class, listing);
        token = login("acme@it.local", "Brand123!");
    }

    @Test
    void secondPrice_isRefused_evenForAnotherRegion() {
        ResponseEntity<Map> response = create(null, null);

        assertThat(response.getStatusCode().value()).isEqualTo(409);
        assertThat((String) response.getBody().get("message"))
                .contains("Für diese Variante gibt es schon einen Preis");
        assertThat(rows()).isEqualTo(1);
    }

    /** Otherwise switching the old price back on would bring the second one in. */
    @Test
    void secondPrice_isRefused_whileTheFirstIsSwitchedOff() {
        jdbc.update("UPDATE listings SET active = false WHERE id = ?", listing);

        assertThat(create(null, null).getStatusCode().value()).isEqualTo(409);
    }

    @Test
    void priceForALaterWindow_isAllowed_butNotAnOverlappingOne() {
        jdbc.update("UPDATE listings SET available_until = ? WHERE id = ?", now.plusDays(5), listing);

        assertThat(create(now.plusDays(4), null).getStatusCode().value()).isEqualTo(409);
        assertThat(create(now.plusDays(5), now.plusDays(9)).getStatusCode().value()).isEqualTo(201);
        // Starts and ends around the second window.
        assertThat(create(now.plusDays(6), now.plusDays(7)).getStatusCode().value()).isEqualTo(409);
        assertThat(rows()).isEqualTo(2);
    }

    @Test
    void newPrice_isAllowed_onceTheOldWindowIsOver() {
        jdbc.update("UPDATE listings SET available_until = ? WHERE id = ?", now.minusDays(1), listing);

        assertThat(create(null, null).getStatusCode().value()).isEqualTo(201);
    }

    @Test
    void severalRequestsAtOnce_createOnePrice() {
        jdbc.update("DELETE FROM listings WHERE id = ?", listing);

        List<CompletableFuture<Integer>> requests = IntStream.range(0, 6)
                .mapToObj(i -> CompletableFuture.supplyAsync(() -> create(null, null).getStatusCode().value()))
                .toList();

        assertThat(requests.stream().map(CompletableFuture::join).toList())
                .containsOnlyOnce(201).containsOnly(201, 409);
        assertThat(rows()).isEqualTo(1);
    }

    private ResponseEntity<Map> create(LocalDateTime from, LocalDateTime until) {
        Map<String, Object> body = new HashMap<>(Map.of("variantId", variant, "priceInputMode", "GROSS",
                "currency", "EUR", "price", "140.00", "region", "US"));
        if (from != null) body.put("availableFrom", from.toString());
        if (until != null) body.put("availableUntil", until.toString());
        return rest.exchange("/products/" + product + "/listings", HttpMethod.POST,
                new HttpEntity<>(body, auth(token)), Map.class);
    }

    private int rows() {
        return jdbc.queryForObject("SELECT COUNT(*) FROM listings WHERE variant_id = ?", Integer.class, variant);
    }
}
