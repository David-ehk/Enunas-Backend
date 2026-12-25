package com.enunas.backend.customer.integration;

import com.enunas.backend.brandpartner.brandshippingprofile.BrandShippingProfile;
import com.enunas.backend.brandpartner.brandshippingprofile.BrandShippingProfileRepository;
import com.enunas.backend.customer.Customer;
import com.enunas.backend.discount.integration.AbstractDiscountIntegrationTest;
import com.enunas.backend.ledger.LedgerEntry;
import com.enunas.backend.ledger.LedgerEntryStatus;
import com.enunas.backend.ledger.LedgerEntryType;
import com.enunas.backend.user.Role;
import com.enunas.backend.user.User;
import jakarta.persistence.EntityManagerFactory;
import org.hibernate.SessionFactory;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.HttpEntity;
import org.springframework.http.HttpMethod;
import org.springframework.http.ResponseEntity;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

/** netSpent on GET /admin/customers and /admin/customers/{id}: what the customer paid minus what was refunded. */
@SuppressWarnings({"rawtypes", "unchecked"})
class CustomerNetSpentIntegrationTest extends AbstractDiscountIntegrationTest {

    @Autowired private BrandShippingProfileRepository brandShippingProfileRepository;
    @Autowired private EntityManagerFactory emf;

    private String admin;
    private BrandFixture brandA;
    private long listingA;   // brand A, 50.00
    private long listingB;   // brand B, 30.00

    @BeforeEach
    void seedShop() {
        seedAdmin();
        admin = login("admin@it.local", "Admin123!");
        brandA = brandWithShipping490("BrandA", "brand-a");
        BrandFixture brandB = brandWithShipping490("BrandB", "brand-b");
        listingA = seedListing(brandA.brand(), brandA.user(), "50.00", 50);
        listingB = seedListing(brandB.brand(), brandB.user(), "30.00", 50);
    }

    @Test
    void paidOrder_countsInFull() {
        long customer = customer("one");
        paidOrder("one", null, listingA, listingB);

        assertThat(netSpent(customer)).isEqualByComparingTo("89.80");
    }

    @Test
    void discountedOrder_countsWhatWasPaid() {
        assertThat(createAdminDiscount(admin, Map.of("code", "TEN", "percent", 0.10)).getStatusCode().value()).isEqualTo(201);
        long customer = customer("one");
        paidOrder("one", "TEN", listingA);

        assertThat(netSpent(customer)).isEqualByComparingTo("49.90"); // 45.00 + 4.90
    }

    @Test
    void cancelledItemWithShippingRefund_54_90() {
        long customer = customer("one");
        cancelBrandBItem(paidOrder("one", null, listingA, listingB));

        assertThat(netSpent(customer)).isEqualByComparingTo("54.90");
    }

    @Test
    void fullRefund_isZero() {
        long customer = customer("one");
        long order = paidOrder("one", null, listingA, listingB);
        post("/admin/orders/" + order + "/cancel", Map.of("reason", "CUSTOMER_REQUEST"));

        assertThat(netSpent(customer)).isEqualByComparingTo("0.00");
    }

    @Test
    void noOrders_isZero() {
        long customer = customer("one");

        assertThat(rawJson("/admin/customers/" + customer)).contains("\"netSpent\":0.00,");
        assertThat(rawJson("/admin/customers")).contains("\"netSpent\":0.00,");
    }

    @Test
    void twoCustomers_areNotMixed() {
        long one = customer("one");
        long two = customer("two");
        paidOrder("one", null, listingA);
        paidOrder("two", null, listingB);

        assertThat(netSpentInList(one)).isEqualByComparingTo("54.90");
        assertThat(netSpentInList(two)).isEqualByComparingTo("34.90");
        assertThat(netSpent(one)).isEqualByComparingTo("54.90");
        assertThat(netSpent(two)).isEqualByComparingTo("34.90");
    }

    @Test
    void listAndSingleCustomer_showTheSameAmount() {
        long customer = customer("one");
        cancelBrandBItem(paidOrder("one", null, listingA, listingB));
        paidOrder("one", null, listingB);

        assertThat(netSpentInList(customer)).isEqualByComparingTo("89.80"); // 54.90 + 34.90
        assertThat(netSpent(customer)).isEqualByComparingTo("89.80");
    }

    @Test
    void excludedTestOrder_stillCounts() {
        long customer = customer("one");
        long order = paidOrder("one", null, listingA);
        jdbc.update("INSERT INTO excluded_orders (order_id, reason, excluded_by, excluded_at) VALUES (?, 'test', 'a', now())", order);

        assertThat(netSpent(customer)).isEqualByComparingTo("54.90");
    }

    @Test
    void payoutTransfer_neverCounts() {
        long customer = customer("one");
        long order = paidOrder("one", null, listingA);
        ledgerRepository.save(LedgerEntry.builder()
                .orderId(order).brandPartnerId(brandA.brand().getId())
                .totalAmount(new BigDecimal("40.00")).platformFee(BigDecimal.ZERO).brandPayout(new BigDecimal("40.00"))
                .commissionRate(BigDecimal.ZERO).entryType(LedgerEntryType.PAYOUT_TRANSFER)
                .status(LedgerEntryStatus.PAID_OUT).payoutEligibleAt(LocalDateTime.now())
                .bookingDate(LocalDate.now()).externalReferenceId("transfer-1").build());

        assertThat(netSpent(customer)).isEqualByComparingTo("54.90");
    }

    @Test
    void list_usesAFixedNumberOfQueries() {
        long one = customer("one");
        paidOrder("one", null, listingA);
        assertThat(netSpentInList(one)).isEqualByComparingTo("54.90");
        long forOneCustomer = statementsForList();

        customer("two");
        customer("three");
        paidOrder("two", null, listingA);
        paidOrder("three", null, listingA);
        long forThreeCustomers = statementsForList();

        assertThat(forThreeCustomers).isEqualTo(forOneCustomer);
    }

    private BrandFixture brandWithShipping490(String name, String slug) {
        BrandFixture b = seedBrand(name, slug, "0.18");
        brandShippingProfileRepository.save(BrandShippingProfile.builder()
                .brandPartner(b.brand()).shippingCost(new BigDecimal("4.90")).currency("EUR").build());
        return b;
    }

    private long customer(String name) {
        User u = seedUser(name + "@it.local", "Customer123!", Role.CUSTOMER);
        return customerRepository.save(Customer.builder().user(u).build()).getId();
    }

    private long paidOrder(String customerName, String code, long... listings) {
        String token = login(customerName + "@it.local", "Customer123!");
        long id = orderId(postOrder(token, code, java.util.Arrays.stream(listings).mapToObj(l -> item(l, 1)).toList()));
        confirmPaid(id);
        return id;
    }

    private void cancelBrandBItem(long orderId) {
        Long itemId = jdbc.queryForObject("SELECT id FROM order_items WHERE order_id = ? AND listing_id_snapshot = ?",
                Long.class, orderId, listingB);
        post("/admin/orders/" + orderId + "/cancel-items",
                Map.of("orderItemIds", List.of(itemId), "reason", "OUT_OF_STOCK", "note", "sold out"));
    }

    private void post(String path, Map<String, Object> body) {
        ResponseEntity<Map> resp = rest.exchange(path, HttpMethod.POST, new HttpEntity<>(body, auth(admin)), Map.class);
        assertThat(resp.getStatusCode().value()).as("%s: %s", path, resp.getBody()).isEqualTo(200);
    }

    private BigDecimal netSpent(long customerId) {
        return amount(rest.exchange("/admin/customers/" + customerId, HttpMethod.GET,
                new HttpEntity<>(auth(admin)), Map.class).getBody());
    }

    private BigDecimal netSpentInList(long customerId) {
        Map page = rest.exchange("/admin/customers", HttpMethod.GET, new HttpEntity<>(auth(admin)), Map.class).getBody();
        return ((List<Map>) page.get("content")).stream()
                .filter(c -> ((Number) c.get("id")).longValue() == customerId)
                .map(this::amount).findFirst().orElseThrow();
    }

    private BigDecimal amount(Map customer) {
        assertThat(customer.get("netSpent")).as("netSpent").isNotNull();
        return new BigDecimal(customer.get("netSpent").toString());
    }

    private String rawJson(String path) {
        return rest.exchange(path, HttpMethod.GET, new HttpEntity<>(auth(admin)), String.class).getBody();
    }

    private long statementsForList() {
        var stats = emf.unwrap(SessionFactory.class).getStatistics();
        stats.setStatisticsEnabled(true);
        stats.clear();
        rawJson("/admin/customers");
        return stats.getPrepareStatementCount();
    }
}
