package com.enunas.backend.product.integration;

import org.springframework.http.HttpEntity;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import com.enunas.backend.brandpartner.BrandPartner;
import com.enunas.backend.discount.integration.AbstractDiscountIntegrationTest;
import com.enunas.backend.product.productlisting.ProductListing;
import com.enunas.backend.product.productlisting.ProductListingRepository;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.http.ResponseEntity;

import java.math.BigDecimal;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * The storefront needs two numbers to render a sale: what the customer pays, and the price it was
 * reduced from. The API only ever returned the first, so a PDP had nothing to strike through.
 *
 * <p>{@code price} keeps its meaning — what is charged — and {@code originalPrice} is the same
 * listing's undiscounted price, present only when there is an actual reduction. "On sale" is
 * therefore exactly "originalPrice is present", with no comparison needed on the client.
 */
class SalePriceIntegrationTest extends AbstractDiscountIntegrationTest {

    @Autowired private ProductListingRepository productListingRepository;

    private long productIdOfListing(long listingId) {
        return productListingRepository.findById(listingId).orElseThrow().getProduct().getId();
    }

    private void putOnSale(long listingId, String discountedEuros) {
        ProductListing listing = productListingRepository.findById(listingId).orElseThrow();
        listing.setDiscountPrice(new BigDecimal(discountedEuros));
        // As if the list price had been charged for the 30 days before the sale.
        listing.setReferencePrice(listing.getPrice());
        productListingRepository.save(listing);
    }

    @SuppressWarnings("unchecked")
    private Map<String, Object> pdp(long productId) {
        ResponseEntity<Map> resp = rest.getForEntity("/products/" + productId, Map.class);
        assertThat(resp.getStatusCode().value()).isEqualTo(200);
        return resp.getBody();
    }

    @Test
    void productOnSale_carriesBothTheChargedPriceAndTheOneToStrikeThrough() {
        BrandPartner brand = seedBrand("Alpha", "alpha", "0.15").brand();
        long listing = seedListing(brand, brand.getUser(), "89.95", 5);
        putOnSale(listing, "59.95");

        Map<String, Object> body = pdp(productIdOfListing(listing));

        assertThat(new BigDecimal(body.get("price").toString())).isEqualByComparingTo("59.95");
        assertThat(new BigDecimal(body.get("originalPrice").toString())).isEqualByComparingTo("89.95");
    }

    @Test
    void productNotOnSale_hasNoOriginalPriceAtAll() {
        BrandPartner brand = seedBrand("Alpha", "alpha", "0.15").brand();
        long listing = seedListing(brand, brand.getUser(), "89.95", 5);

        Map<String, Object> body = pdp(productIdOfListing(listing));

        assertThat(new BigDecimal(body.get("price").toString())).isEqualByComparingTo("89.95");
        // Null rather than a copy of price: the client must not have to compare the two to decide
        // whether to render a strikethrough.
        assertThat(body.get("originalPrice")).isNull();
    }

    /**
     * The case two independent MIN() aggregates get wrong. This product has a cheap listing that is
     * NOT discounted and an expensive one that is: the lowest charged price is 40.00 (undiscounted),
     * while the lowest list price across the listings is also 40.00 — but the lowest DISCOUNTED
     * price belongs to the 120.00 listing. Pairing "cheapest current" with "lowest list price"
     * would advertise a sale that does not exist on the listing being sold.
     */
    @Test
    void severalListings_pairThePriceWithItsOwnListingNotTheCheapestElsewhere() {
        BrandPartner brand = seedBrand("Alpha", "alpha", "0.15").brand();
        long plainCheapListing = seedListing(brand, brand.getUser(), "40.00", 5);
        long discountedDearListing = seedListing(brand, brand.getUser(), "120.00", 5);
        putOnSale(discountedDearListing, "70.00");

        // Both listings hang off their own products from seedListing, so join them onto one product
        // to get two sellable listings for a single PDP.
        long productId = productIdOfListing(plainCheapListing);
        ProductListing dear = productListingRepository.findById(discountedDearListing).orElseThrow();
        jdbc.update("UPDATE listings SET product_id = ? WHERE id = ?", productId, dear.getId());

        Map<String, Object> body = pdp(productId);

        // 40.00 is what is charged, and it is not a sale — so nothing to strike through.
        assertThat(new BigDecimal(body.get("price").toString())).isEqualByComparingTo("40.00");
        assertThat(body.get("originalPrice")).isNull();
    }

    /**
     * The per-variant view. A PDP that has a colour and size selected must price THAT listing, not
     * the cheapest one on the product — so the listing carries its own currentPrice/originalPrice,
     * with the same "null means not on sale" contract.
     */
    @SuppressWarnings("unchecked")
    @Test
    void listingCarriesItsOwnPricePair_independentOfTheProductLevelOne() {
        BrandPartner brand = seedBrand("Alpha", "alpha", "0.15").brand();
        long cheapListing = seedListing(brand, brand.getUser(), "40.00", 5);
        long dearListing = seedListing(brand, brand.getUser(), "120.00", 5);
        putOnSale(dearListing, "70.00");

        long productId = productIdOfListing(cheapListing);
        jdbc.update("UPDATE listings SET product_id = ? WHERE id = ?", productId, dearListing);

        List<Map<String, Object>> listings = rest.getForObject(
                "/products/" + productId + "/listings", List.class);

        Map<String, Object> cheap = listings.stream()
                .filter(l -> ((Number) l.get("id")).longValue() == cheapListing).findFirst().orElseThrow();
        Map<String, Object> dear = listings.stream()
                .filter(l -> ((Number) l.get("id")).longValue() == dearListing).findFirst().orElseThrow();

        // The cheapest listing is not on sale, even though the product's other listing is.
        assertThat(new BigDecimal(cheap.get("currentPrice").toString())).isEqualByComparingTo("40.00");
        assertThat(cheap.get("originalPrice")).isNull();

        // The discounted one prices itself, not the product-level figure.
        assertThat(new BigDecimal(dear.get("currentPrice").toString())).isEqualByComparingTo("70.00");
        assertThat(new BigDecimal(dear.get("originalPrice").toString())).isEqualByComparingTo("120.00");
    }

    /** "No sale" is null only: a stored 0 would be copied into new listings and rejected there (V56). */
    @Test
    void theDatabaseRefusesAZeroSalePrice() {
        BrandPartner brand = seedBrand("Alpha", "alpha", "0.15").brand();
        long listing = seedListing(brand, brand.getUser(), "89.95", 5);

        for (String column : List.of("discount_price", "discount_price_net")) {
            assertThatThrownBy(() ->
                            jdbc.update("UPDATE listings SET " + column + " = 0 WHERE id = ?", listing))
                    .as(column)
                    .isInstanceOf(DataIntegrityViolationException.class);
        }
    }

    // ===== 0 < discountPrice < price =====

    @Test
    void createListing_rejectsASalePriceThatIsNotBetweenZeroAndThePrice() {
        BrandPartner brand = seedBrand("Alpha", "alpha", "0.15").brand();
        long listing = seedListing(brand, brand.getUser(), "100.00", 5);
        long productId = productIdOfListing(listing);
        long variantId = jdbc.queryForObject("SELECT variant_id FROM listings WHERE id = ?", Long.class, listing);

        for (String mode : new String[] {"GROSS", "NET"}) {
            for (String sale : new String[] {"0", "100.00", "120.00"}) {
                assertThat(send(HttpMethod.POST, "/products/" + productId + "/listings", Map.of(
                        "variantId", variantId, "priceInputMode", mode, "currency", "EUR",
                        "price", "100.00", "discountPrice", sale)).getStatusCode())
                        .as("%s %s", mode, sale).isEqualTo(HttpStatus.BAD_REQUEST);
            }
        }
        assertThat(productListingRepository.findByProductId(productId)).hasSize(1);
    }

    @Test
    void createListing_inAnotherCurrencyThanEuro_is400() {
        BrandPartner brand = seedBrand("Alpha", "alpha", "0.15").brand();
        long listing = seedListing(brand, brand.getUser(), "100.00", 5);
        long productId = productIdOfListing(listing);
        long variantId = jdbc.queryForObject("SELECT variant_id FROM listings WHERE id = ?", Long.class, listing);

        assertThat(send(HttpMethod.POST, "/products/" + productId + "/listings", Map.of("variantId", variantId,
                "priceInputMode", "GROSS", "currency", "HUF", "price", "100.00")).getStatusCode())
                .isEqualTo(HttpStatus.BAD_REQUEST);
        assertThat(productListingRepository.findByProductId(productId)).hasSize(1);
    }

    @Test
    void updateListing_rejectsASaleAtOrAboveThePrice_fromEitherSide() {
        BrandPartner brand = seedBrand("Alpha", "alpha", "0.15").brand();
        long listing = seedListing(brand, brand.getUser(), "100.00", 5);
        String path = "/products/" + productIdOfListing(listing) + "/listings/" + listing;

        assertThat(send(HttpMethod.PUT, path, Map.of("discountPrice", "100.00")).getStatusCode())
                .isEqualTo(HttpStatus.BAD_REQUEST);
        assertThat(send(HttpMethod.PUT, path, Map.of("discountPrice", "70.00")).getStatusCode())
                .isEqualTo(HttpStatus.OK);
        // Lowering the price under the running sale is the same violation.
        ResponseEntity<Map> res = send(HttpMethod.PUT, path, Map.of("price", "60.00"));

        assertThat(res.getStatusCode()).isEqualTo(HttpStatus.BAD_REQUEST);
        assertThat(res.getBody().get("message"))
                .isEqualTo("discountPrice must be greater than 0 and lower than price");
        assertThat(productListingRepository.findById(listing).orElseThrow().getPrice())
                .isEqualByComparingTo("100.00");
    }

    @Test
    void updateListing_zeroDiscountPriceRemovesTheSale() {
        BrandPartner brand = seedBrand("Alpha", "alpha", "0.15").brand();
        long listing = seedListing(brand, brand.getUser(), "100.00", 5);
        putOnSale(listing, "70.00");
        String path = "/products/" + productIdOfListing(listing) + "/listings/" + listing;

        assertThat(send(HttpMethod.PUT, path, Map.of("discountPrice", 0)).getStatusCode()).isEqualTo(HttpStatus.OK);

        ProductListing stored = productListingRepository.findById(listing).orElseThrow();
        assertThat(stored.getDiscountPrice()).isNull();
        assertThat(stored.getDiscountPriceNet()).isNull();
    }

    // ===== PAngV §11: strike through the lowest price of the last 30 days =====

    @Test
    void aSaleSetThroughTheApi_strikesThroughTheLowestPriceChargedBeforeIt() {
        BrandPartner brand = seedBrand("Alpha", "alpha", "0.15").brand();
        long listing = seedListing(brand, brand.getUser(), "100.00", 5);
        long productId = productIdOfListing(listing);
        String path = "/products/" + productId + "/listings/" + listing;

        // 80 for a while, then raised to 120 just before "reducing" to 90: that is no reduction.
        for (Map<String, Object> change : List.<Map<String, Object>>of(
                Map.of("price", "80.00"), Map.of("price", "120.00"), Map.of("discountPrice", "90.00"))) {
            assertThat(send(HttpMethod.PUT, path, change).getStatusCode()).isEqualTo(HttpStatus.OK);
        }
        assertThat(pdp(productId).get("originalPrice")).isNull();

        // A sale below the 80 does count, and is measured against 80, not against the list price of 120.
        assertThat(send(HttpMethod.PUT, path, Map.of("discountPrice", "70.00")).getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(new BigDecimal(pdp(productId).get("originalPrice").toString())).isEqualByComparingTo("80.00");
    }

    private ResponseEntity<Map> send(HttpMethod method, String path, Map<String, Object> body) {
        return rest.exchange(path, method, new HttpEntity<>(body, auth(login("alpha@it.local", "Brand123!"))), Map.class);
    }

    /** Complete-The-Look cards carry the same pair, so a sale is visible on the card too. */
    @SuppressWarnings("unchecked")
    @Test
    void completeTheLookCard_carriesTheSamePricePair() {
        BrandPartner brand = seedBrand("Alpha", "alpha", "0.15").brand();
        long mainListing = seedListing(brand, brand.getUser(), "89.95", 5);
        long relatedListing = seedListing(brand, brand.getUser(), "50.00", 5);
        putOnSale(relatedListing, "35.00");

        long mainProduct = productIdOfListing(mainListing);
        long relatedProduct = productIdOfListing(relatedListing);
        jdbc.update("UPDATE products SET complete_the_look_enabled = true WHERE id = ?", mainProduct);
        jdbc.update("INSERT INTO product_complete_the_look (product_id, related_product_id) VALUES (?, ?)",
                mainProduct, relatedProduct);

        List<Map<String, Object>> cards =
                (List<Map<String, Object>>) pdp(mainProduct).get("completeTheLookProducts");

        assertThat(cards).hasSize(1);
        assertThat(new BigDecimal(cards.get(0).get("price").toString())).isEqualByComparingTo("35.00");
        assertThat(new BigDecimal(cards.get(0).get("originalPrice").toString())).isEqualByComparingTo("50.00");
    }
}
