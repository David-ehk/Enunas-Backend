package com.enunas.backend.order.integration;

import com.enunas.backend.brandpartner.brandpayoutprofile.BrandPayoutProfile;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.springframework.http.HttpEntity;
import org.springframework.http.HttpMethod;
import org.springframework.http.ResponseEntity;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * What an old cart may still buy (ISS-0071): nothing of a product that was hidden, rejected, switched
 * off or archived, and nothing of a brand that is not active, although the listing itself is still on.
 * What was ordered before stays an ordinary order.
 */
@SuppressWarnings({"rawtypes", "unchecked"})
class UnavailableProductCheckoutIntegrationTest extends AbstractReturnRefundIntegrationTest {

    // ===== new orders =====

    @ParameterizedTest
    @CsvSource({"products,SUSPENDED", "products,REJECTED", "products,INACTIVE", "products,ARCHIVED",
            "brand_partners,SUSPENDED", "brand_partners,REJECTED", "brand_partners,PENDING_REVIEW"})
    void previewAndOrder_areRefused_andNameTheListing(String table, String status) {
        BrandFixture gone = seedBrand("Gone", "gone", "0.18");
        BrandFixture open = seedBrand("Open", "open", "0.18");
        long buyable = seedListing(open.brand(), open.user(), "50.00", 5);
        long listing = seedListing(gone.brand(), gone.user(), "100.00", 5);
        String customer = customer();
        List<Map<String, Object>> cart = List.of(item(buyable, 1), item(listing, 1));
        assertThat(preview(customer, cart).getStatusCode().value()).isEqualTo(200);

        jdbc.update("UPDATE " + table + " SET status = ? WHERE id = (SELECT "
                + (table.equals("products") ? "p.id" : "p.brand_id")
                + " FROM products p JOIN listings l ON l.product_id = p.id WHERE l.id = ?)", status, listing);

        assertRefused(preview(customer, cart), "Listing " + listing + " is no longer available");
        assertRefused(postOrder(customer, null, cart), "Listing " + listing + " is no longer available");
        assertThat(jdbc.queryForObject("SELECT count(*) FROM orders", Long.class)).isZero();
        assertThat(postOrder(customer, null, List.of(item(buyable, 1))).getStatusCode().value())
                .as("the rest of the cart").isEqualTo(201);
    }

    /** The first line's currency used to count for the whole sum: 1000 EUR could be paid as 1000 HUF. */
    @Test
    void listingInAnotherCurrency_cannotBeOrdered() {
        BrandFixture a = seedBrand("BrandA", "brand-a", "0.18");
        long forint = seedListing(a.brand(), a.user(), "10.00", 5);
        long euro = seedListing(a.brand(), a.user(), "1000.00", 5);
        jdbc.update("UPDATE listings SET currency = 'HUF' WHERE id = ?", forint);
        String customer = customer();
        List<Map<String, Object>> cart = List.of(item(forint, 1), item(euro, 1));

        assertRefused(preview(customer, cart), "Listing " + forint + " is no longer available");
        assertRefused(postOrder(customer, null, cart), "Listing " + forint + " is no longer available");
        assertThat(jdbc.queryForObject("SELECT count(*) FROM orders", Long.class)).isZero();
    }

    /** Every line is checked, not only the first one. */
    @Test
    void listingInAnotherCurrency_cannotBeOrdered_whenTheEuroLineComesFirst() {
        BrandFixture a = seedBrand("BrandA", "brand-a", "0.18");
        long forint = seedListing(a.brand(), a.user(), "10.00", 5);
        long euro = seedListing(a.brand(), a.user(), "1000.00", 5);
        jdbc.update("UPDATE listings SET currency = 'HUF' WHERE id = ?", forint);
        String customer = customer();
        List<Map<String, Object>> cart = List.of(item(euro, 1), item(forint, 1));

        assertRefused(preview(customer, cart), "Listing " + forint + " is no longer available");
        assertRefused(postOrder(customer, null, cart), "Listing " + forint + " is no longer available");
        assertThat(jdbc.queryForObject("SELECT count(*) FROM orders", Long.class)).isZero();
    }

    /** The date answers come first: an item that is only not on sale yet must not be called gone. */
    @Test
    void dateChecks_keepTheirOwnAnswer_alsoWhileTheBrandIsSuspended() {
        BrandFixture a = seedBrand("BrandA", "brand-a", "0.18");
        long off = seedListing(a.brand(), a.user(), "100.00", 5);
        long drop = seedListing(a.brand(), a.user(), "100.00", 5);
        long soon = seedListing(a.brand(), a.user(), "100.00", 5);
        LocalDateTime dropAt = LocalDateTime.now().plusDays(7).withNano(0).withSecond(1);
        LocalDate release = LocalDate.now().plusDays(30);
        jdbc.update("UPDATE listings SET active = false WHERE id = ?", off);
        jdbc.update("UPDATE listings SET available_from = ? WHERE id = ?", dropAt, drop);
        long soonProduct = jdbc.queryForObject("SELECT product_id FROM listings WHERE id = ?", Long.class, soon);
        jdbc.update("UPDATE products SET release_date = ? WHERE id = ?", release, soonProduct);
        String customer = customer();
        setBrand(admin(), a.brand().getId(), "suspend");

        assertRefused(postOrder(customer, null, List.of(item(off, 1))), "Listing " + off + " is not active");
        assertRefused(postOrder(customer, null, List.of(item(drop, 1))),
                "Listing " + drop + " is not yet available (drop: " + dropAt + ")");
        assertRefused(postOrder(customer, null, List.of(item(soon, 1))),
                "Product " + soonProduct + " is not yet released (releases " + release + ")");
    }

    @Test
    void afterReactivation_theOldCartCanBeOrdered() {
        BrandFixture a = seedBrand("BrandA", "brand-a", "0.18");
        long listing = seedListing(a.brand(), a.user(), "100.00", 5);
        String customer = customer(), admin = admin();
        setBrand(admin, a.brand().getId(), "suspend");
        assertThat(postOrder(customer, null, List.of(item(listing, 1))).getStatusCode().value()).isEqualTo(409);

        setBrand(admin, a.brand().getId(), "approve");

        assertThat(preview(customer, List.of(item(listing, 1))).getStatusCode().value()).isEqualTo(200);
        assertThat(postOrder(customer, null, List.of(item(listing, 1))).getStatusCode().value()).isEqualTo(201);
    }

    // ===== orders that exist already =====

    /** The payment was already running when the brand was suspended: it is confirmed like any other. */
    @Test
    void runningPayment_isStillConfirmed_andTheOrderCanBeShippedReturnedAndRefunded() {
        BrandFixture a = seedBrand("BrandA", "brand-a", "0.18");
        long listing = seedListing(a.brand(), a.user(), "100.00", 5);
        String customer = customer(), admin = admin();
        long oid = orderId(postOrder(customer, null, List.of(item(listing, 1))));

        setBrand(admin, a.brand().getId(), "suspend");
        confirmPaid(oid);

        assertThat(orderStatus(oid)).isEqualTo("PAID");
        assertThat(stockOfItem(itemIdOf(oid, listing))).isEqualTo(4);
        String brand = login("brand-a@it.local", "Brand123!");
        assertThat(ship(brand, oid).getStatusCode().value()).isEqualTo(200);
        assertThat(adminSetStatus(admin, oid, "DELIVERED").getStatusCode().value()).isEqualTo(200);
        assertThat(requestReturn(customer, oid, null, null).getStatusCode().value()).isEqualTo(200);
        String rn = returnNumberOf(oid, a.brand().getId());
        assertThat(approve(admin, rn).getStatusCode().value()).isEqualTo(200);
        assertThat(brandReceive(brand, rn).getStatusCode().value()).isEqualTo(200);
        assertThat(releaseRefund(admin, rn, null).getStatusCode().value()).isEqualTo(200);
        confirmRefunds(oid);
        assertThat(returnRow(rn).get("status")).isEqualTo("REFUNDED");
    }

    /**
     * The brand's share of a paid order is not lost: it leaves the hold while the brand is suspended.
     * Creating new payouts pauses until the reactivation (PayoutService.generatePayouts, unchanged).
     */
    @Test
    void moneyOfAPaidOrder_leavesTheHoldWhileSuspended_andIsPaidOutAfterReactivation() {
        BrandFixture a = seedBrand("BrandA", "brand-a", "0.18");
        brandPayoutProfileRepository.save(BrandPayoutProfile.builder()
                .brandPartner(a.brand()).iban("DE89370400440532013000").bankAccountHolder("BrandA GmbH").build());
        long listing = seedListing(a.brand(), a.user(), "100.00", 5);
        String customer = customer(), admin = admin();
        long oid = orderId(postOrder(customer, null, List.of(item(listing, 1))));
        confirmPaid(oid);
        setBrand(admin, a.brand().getId(), "suspend");

        releaseAllPending(oid);

        BigDecimal balance = brandEconomicsRepository.findByBrandPartner_Id(a.brand().getId())
                .orElseThrow().getPayoutBalance();
        assertThat(balance).isPositive();
        rest.exchange("/admin/payouts/generate", HttpMethod.POST, new HttpEntity<>(auth(admin)), List.class);
        assertThat(jdbc.queryForObject("SELECT count(*) FROM payouts", Long.class)).isZero();
        setBrand(admin, a.brand().getId(), "approve");
        generateApproveAndPayPayout(admin, a.brand().getId(), "SEPA-1");
        // Two transfers, goods and shipping; the helper pays the last one only.
        assertThat(jdbc.queryForObject("SELECT sum(amount) FROM payouts", BigDecimal.class))
                .isEqualByComparingTo(balance);
    }

    // ===== helpers =====

    private String customer() {
        seedCustomer();
        return login("customer@it.local", "Customer123!");
    }

    private String admin() {
        seedAdmin();
        return login("admin@it.local", "Admin123!");
    }

    private void setBrand(String admin, long brandId, String action) {
        ResponseEntity<Map> resp = rest.exchange("/admin/brands/" + brandId + "/" + action, HttpMethod.POST,
                new HttpEntity<>(auth(admin)), Map.class);
        assertThat(resp.getStatusCode().value()).as("%s: %s", action, resp.getBody()).isEqualTo(200);
    }

    private ResponseEntity<Map> preview(String token, List<Map<String, Object>> items) {
        return rest.exchange("/orders/preview", HttpMethod.POST, new HttpEntity<>(Map.of(
                "items", items,
                "shippingAddress", Map.of("firstName", "John", "lastName", "Doe", "street", "Hauptstrasse",
                        "houseNumber", "1", "city", "Berlin", "postalCode", "10115", "country", "DE")),
                auth(token)), Map.class);
    }

    private static void assertRefused(ResponseEntity<Map> resp, String message) {
        assertThat(resp.getStatusCode().value()).as("%s", resp.getBody()).isEqualTo(409);
        assertThat(resp.getBody().get("message")).isEqualTo(message);
    }
}
