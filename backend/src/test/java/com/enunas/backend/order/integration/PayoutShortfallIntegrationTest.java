package com.enunas.backend.order.integration;

import com.enunas.backend.brandpartner.brandeconomics.BrandEconomics;
import com.enunas.backend.brandpartner.brandpayoutprofile.BrandPayoutProfile;
import com.enunas.backend.brandpartner.brandshippingprofile.BrandShippingProfile;
import com.enunas.backend.brandpartner.brandshippingprofile.BrandShippingProfileRepository;
import com.enunas.backend.ledger.ReconciliationService;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.HttpEntity;
import org.springframework.http.HttpMethod;
import org.springframework.http.ResponseEntity;

import java.math.BigDecimal;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * A return while the brand's payouts are open (audit P1, ISS-0060). Brand A sells 50.00 and 29.95 with
 * its own 15 % code: 59.57 product + 4.90 shipping = 64.47 for the brand, 72.86 paid by the customer.
 */
@SuppressWarnings("rawtypes")
class PayoutShortfallIntegrationTest extends AbstractReturnRefundIntegrationTest {

    @Autowired ReconciliationService reconciliationService;
    @Autowired BrandShippingProfileRepository brandShippingProfileRepository;

    @Test
    void returnAfterTheApproval_becomesDebtAndTheNextSalePaysItBack() {
        ReturnFixture f = releasedSaleWithOpenPayouts();
        long revenue = openPayout(f, "REVENUE", "59.57");
        long shipping = openPayout(f, "SHIPPING", "4.90");
        assertThat(approvePayout(f, revenue).getStatusCode().value()).isEqualTo(200);
        assertThat(approvePayout(f, shipping).getStatusCode().value()).isEqualTo(200);
        assertBalanceAndDebt(f, "64.47", "0.00");

        returnEverything(f);
        assertBalanceAndDebt(f, "0.00", "0.00");

        assertThat(payPayout(f, revenue, "BANK-1").getStatusCode().value()).isEqualTo(200);
        assertBalanceAndDebt(f, "0.00", "59.57");
        assertThat(payPayout(f, shipping, "BANK-2").getStatusCode().value()).isEqualTo(200);
        assertBalanceAndDebt(f, "0.00", "64.47");

        // 115.97 gives 95.10 product + 4.90 shipping = 100.00 for the brand.
        var brand = brandPartnerRepository.findById(f.brandAId()).orElseThrow();
        long listing = seedListing(brand, userRepository.findByEmail("brand-a@it.local").orElseThrow(), "115.97", 5);
        long next = orderId(postOrder(f.customerToken(), null, List.of(item(listing, 1))));
        confirmPaid(next);
        assertThat(economics(f).getPendingBalance()).isEqualByComparingTo("100.00");
        releaseAllPending(next);
        assertBalanceAndDebt(f, "35.53", "0.00");

        generate(f);
        assertThat(jdbc.queryForObject("SELECT SUM(amount) FROM payouts WHERE status = 'PENDING'", BigDecimal.class))
                .isEqualByComparingTo("35.53");
    }

    @Test
    void returnBeforeTheApproval_isRefusedWith409() {
        ReturnFixture f = releasedSaleWithOpenPayouts();
        long revenue = openPayout(f, "REVENUE", "59.57");
        long shipping = openPayout(f, "SHIPPING", "4.90");
        returnEverything(f);

        for (long id : List.of(revenue, shipping)) {
            ResponseEntity<Map> refused = approvePayout(f, id);
            assertThat(refused.getStatusCode().value()).isEqualTo(409);
            assertThat(String.valueOf(refused.getBody())).contains("Erstattung").contains("stornieren");
            assertThat(jdbc.queryForObject("SELECT status FROM payouts WHERE id = ?", String.class, id))
                    .isEqualTo("PENDING");
        }
    }

    @Test
    void twoCorrectPayouts_areBothApprovedAlsoWhenTheFirstIsAlreadyPaid() {
        ReturnFixture f = releasedSaleWithOpenPayouts();
        long revenue = openPayout(f, "REVENUE", "59.57");
        long shipping = openPayout(f, "SHIPPING", "4.90");

        assertThat(approvePayout(f, revenue).getStatusCode().value()).isEqualTo(200);
        assertThat(payPayout(f, revenue, "BANK-1").getStatusCode().value()).isEqualTo(200);
        assertBalanceAndDebt(f, "4.90", "0.00");
        assertThat(approvePayout(f, shipping).getStatusCode().value()).isEqualTo(200);
        assertThat(payPayout(f, shipping, "BANK-2").getStatusCode().value()).isEqualTo(200);
        assertBalanceAndDebt(f, "0.00", "0.00");
    }

    // ===== Steps =====

    private ReturnFixture releasedSaleWithOpenPayouts() {
        seedCustomer();
        seedAdmin();
        BrandFixture a = seedBrand("BrandA", "brand-a", "0.18");
        brandPayoutProfileRepository.save(BrandPayoutProfile.builder().brandPartner(a.brand())
                .iban("DE89370400440532013000").bankAccountHolder("BrandA GmbH").build());
        brandShippingProfileRepository.save(BrandShippingProfile.builder().brandPartner(a.brand())
                .shippingCost(new BigDecimal("4.90")).build());
        long la1 = seedListing(a.brand(), a.user(), "50.00", 5);
        long la2 = seedListing(a.brand(), a.user(), "29.95", 5);
        String admin = login("admin@it.local", "Admin123!");
        String customer = login("customer@it.local", "Customer123!");
        String brand = login("brand-a@it.local", "Brand123!");
        assertThat(createBrandDiscount(brand, Map.of("code", "BRANDA15", "percent", 0.15)).getStatusCode().value())
                .isEqualTo(201);
        long oid = orderId(postOrder(customer, "BRANDA15", List.of(item(la1, 1), item(la2, 1))));
        assertThat((BigDecimal) orderRow(oid).get("total")).isEqualByComparingTo("72.86");
        confirmPaid(oid);
        assertThat(ship(brand, oid).getStatusCode().value()).isEqualTo(200);
        assertThat(adminSetStatus(admin, oid, "DELIVERED").getStatusCode().value()).isEqualTo(200);
        releaseAllPending(oid);
        ReturnFixture f = new ReturnFixture(oid, a.brand().getId(), 0, itemIdOf(oid, la1), itemIdOf(oid, la2), 0,
                admin, customer, brand, null);
        generate(f);
        return f;
    }

    private void returnEverything(ReturnFixture f) {
        String rn = receivedReturn(f, null, null);
        assertThat(releaseRefund(f.adminToken(), rn, null).getStatusCode().value()).isEqualTo(200);
        confirmRefunds(f.orderId());
        assertThat(orderStatus(f.orderId())).isEqualTo("REFUNDED");
    }

    private void generate(ReturnFixture f) {
        assertThat(rest.exchange("/admin/payouts/generate", HttpMethod.POST,
                new HttpEntity<>(auth(f.adminToken())), List.class).getStatusCode().value()).isEqualTo(200);
    }

    private long openPayout(ReturnFixture f, String type, String amount) {
        Map<String, Object> row = jdbc.queryForMap(
                "SELECT id, amount FROM payouts WHERE brand_partner_id = ? AND type = ?", f.brandAId(), type);
        assertThat((BigDecimal) row.get("amount")).isEqualByComparingTo(amount);
        return ((Number) row.get("id")).longValue();
    }

    private ResponseEntity<Map> approvePayout(ReturnFixture f, long id) {
        return rest.exchange("/admin/payouts/" + id + "/approve", HttpMethod.POST,
                new HttpEntity<>(auth(f.adminToken())), Map.class);
    }

    private ResponseEntity<Map> payPayout(ReturnFixture f, long id, String reference) {
        return rest.exchange("/admin/payouts/" + id + "/paid", HttpMethod.POST,
                new HttpEntity<>(Map.of("externalReference", reference), auth(f.adminToken())), Map.class);
    }

    private BrandEconomics economics(ReturnFixture f) {
        return brandEconomicsRepository.findByBrandPartner_Id(f.brandAId()).orElseThrow();
    }

    /** Also checks that the ledger agrees. */
    private void assertBalanceAndDebt(ReturnFixture f, String balance, String debt) {
        assertThat(economics(f).getPayoutBalance()).isEqualByComparingTo(balance);
        assertThat(economics(f).getOutstandingDebt()).isEqualByComparingTo(debt);
        assertThat(reconciliationService.checkBrand(f.brandAId()).drift()).isEqualByComparingTo("0.00");
    }
}
