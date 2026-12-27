package com.enunas.backend.business.report;

import com.enunas.backend.business.shared.BerlinMonths;
import com.enunas.backend.business.AbstractBusinessIntegrationTest;
import com.enunas.backend.business.entry.BusinessEntry;
import com.enunas.backend.business.entry.BusinessEntryRepository;
import com.enunas.backend.business.entry.EntryCategory;
import com.enunas.backend.business.entry.EntryType;
import com.enunas.backend.business.entry.VatTreatment;
import com.enunas.backend.business.report.dto.MonthOverview;
import com.enunas.backend.user.Role;
import com.enunas.backend.customer.Customer;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.HttpMethod;

import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.time.YearMonth;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

class OverviewCustomersIntegrationTest extends AbstractBusinessIntegrationTest {

    static final YearMonth JAN = YearMonth.of(2026, 1);
    static final YearMonth FEB = YearMonth.of(2026, 2);
    static final LocalDateTime IN_JAN = LocalDateTime.parse("2026-01-10T12:00");
    static final LocalDateTime IN_FEB = LocalDateTime.parse("2026-02-10T12:00");

    @Autowired OverviewService overview;
    @Autowired BusinessEntryRepository entries;

    String token;
    long listing;
    int brands;

    @BeforeEach
    void setUp() {
        seedCustomer();
        BrandFixture acme = seedBrand("Acme", "acme", "0.15");
        listing = seedListing(acme.brand(), acme.user(), "119.00", 50);
        token = login("customer@it.local", "Customer123!");
    }

    private String secondBuyerToken() {
        var u = seedUser("second@it.local", "Customer123!", Role.CUSTOMER);
        customerRepository.save(Customer.builder().user(u).build());
        return login("second@it.local", "Customer123!");
    }

    private long paidOrder(String buyerToken, LocalDateTime utc) {
        long id = orderId(postOrder(buyerToken, null, List.of(item(listing, 1))));
        confirmPaid(id);
        backdateLedger(id, utc);
        return id;
    }

    private MonthOverview one(YearMonth m) {
        return overview.months(m, m).get(0);
    }

    @Test
    void offerOrders_areCountedWithWhatTheyCost_untilTheyAreCancelled() {
        long offer = offerOrder(IN_JAN);
        offerOrder(IN_JAN);
        offerOrder(IN_FEB);
        long otherDiscount = paidOrder(token, IN_JAN);
        jdbc.update("UPDATE order_items SET platform_discount_share = 7 WHERE order_id = ?", otherDiscount);

        assertThat(one(JAN).upsellOrders()).isEqualTo(2);
        assertThat(one(JAN).upsellCost()).isEqualByComparingTo("20.00");
        assertThat(one(FEB).upsellOrders()).isEqualTo(1);

        jdbc.update("UPDATE orders SET status = 'CANCELLED' WHERE id = ?", offer);
        assertThat(one(JAN).upsellOrders()).isEqualTo(1);
        assertThat(one(JAN).upsellCost()).isEqualByComparingTo("10.00");
    }

    private long offerOrder(LocalDateTime utc) {
        long id = paidOrder(token, utc);
        markAsOffer(id);
        return id;
    }

    @Test
    void offerOrder_costsNothing_onceOnlyTheOfferItemIsCancelledOrRefunded() {
        long cancelled = offerOrderWithSecondItem();
        long returned = offerOrderWithSecondItem();
        offerOrderWithSecondItem();
        assertThat(one(JAN).upsellOrders()).isEqualTo(3);

        jdbc.update("UPDATE order_items SET cancelled_at = now() WHERE order_id = ? AND platform_discount_share = 10", cancelled);
        jdbc.update("INSERT INTO returns (return_number, order_id, user_id, status) "
                + "SELECT 'RET-T', id, buyer_id, 'REFUNDED' FROM orders WHERE id = ?", returned);
        jdbc.update("INSERT INTO return_items (return_order_id, order_item_id, quantity_returned) SELECT r.id, i.id, 1 "
                + "FROM returns r JOIN order_items i ON i.order_id = r.order_id WHERE i.platform_discount_share = 10");

        assertThat(one(JAN).upsellOrders()).isEqualTo(1);
        assertThat(one(JAN).upsellCost()).isEqualByComparingTo("10.00");
    }

    private long offerOrderWithSecondItem() {
        BrandFixture other = seedBrand("Other" + ++brands, "other" + brands, "0.15");
        long second = seedListing(other.brand(), other.user(), "50.00", 5);
        long id = orderId(postOrder(token, null, List.of(item(listing, 1), item(second, 1))));
        confirmPaid(id);
        backdateLedger(id, IN_JAN);
        markAsOffer(id);
        jdbc.update("UPDATE order_items SET platform_discount_share = 0 WHERE order_id = ? "
                + "AND id <> (SELECT MIN(id) FROM order_items WHERE order_id = ?)", id, id);
        return id;
    }

    private void markAsOffer(long id) {
        jdbc.update("INSERT INTO upsell_offer (order_id, customer_id, percent, status, created_at) "
                + "SELECT id, buyer_id, 10, 'REDEEMED', now() FROM orders WHERE id = ?", id);
        jdbc.update("UPDATE orders SET upsell_offer_id = (SELECT id FROM upsell_offer WHERE order_id = orders.id) WHERE id = ?", id);
        jdbc.update("UPDATE order_items SET platform_discount_share = 10 WHERE order_id = ?", id);
    }

    @Test
    void repeatBuyerIsNewOnlyInFirstMonth() {
        paidOrder(token, IN_JAN);
        paidOrder(token, IN_FEB);
        assertThat(one(JAN).newCustomers()).isEqualTo(1);
        assertThat(one(JAN).orderingCustomers()).isEqualTo(1);
        assertThat(one(FEB).newCustomers()).isZero();
        assertThat(one(FEB).orderingCustomers()).isEqualTo(1);
    }

    @Test
    void excludedFirstOrder_makesLaterOrderTheNewCustomerMonth() {
        long first = paidOrder(token, IN_JAN);
        paidOrder(token, IN_FEB);
        jdbc.update("INSERT INTO excluded_orders (order_id, excluded_at, excluded_by, reason) "
                + "VALUES (?, now(), 'admin', 'test')", first);
        assertThat(one(JAN).newCustomers()).isZero();
        assertThat(one(JAN).orderingCustomers()).isZero();
        assertThat(one(FEB).newCustomers()).isEqualTo(1);
    }

    @Test
    void refundDoesNotRemoveNewCustomer() {
        long o = paidOrder(token, IN_JAN);
        var resp = rest.exchange("/admin/orders/" + o + "/cancel", HttpMethod.POST,
                admin(Map.of("reason", "CUSTOMER_REQUEST")), Map.class);
        assertThat(resp.getStatusCode().is2xxSuccessful()).isTrue();
        backdateLedger(o, IN_JAN);
        assertThat(jdbc.queryForObject("SELECT count(*) FROM ledger_entries WHERE order_id = ? "
                + "AND entry_type = 'REFUND_REVERSAL'", Long.class, o)).isPositive();
        assertThat(one(JAN).newCustomers()).isEqualTo(1);
    }

    @Test
    void multiItemOrderPlatformDiscountCountedOnce() {
        BrandFixture zeta = seedBrand("Zeta", "zeta", "0.20");
        long zetaListing = seedListing(zeta.brand(), zeta.user(), "119.00", 50);
        seedAdmin();
        createAdminDiscount(login("admin@it.local", "Admin123!"), Map.of("code", "TESTADMIN10", "percent", 0.10));
        long id = orderId(postOrder(token, "TESTADMIN10", List.of(item(listing, 1), item(zetaListing, 1))));
        confirmPaid(id);
        backdateLedger(id, IN_JAN);

        assertThat(jdbc.queryForObject("SELECT count(*) FROM ledger_entries WHERE order_id = ? "
                + "AND entry_type = 'ORDER_PAYMENT'", Long.class, id)).isGreaterThan(1);
        BigDecimal stored = jdbc.queryForObject("SELECT platform_discount_amount FROM orders WHERE id = ?",
                BigDecimal.class, id);
        assertThat(stored).isEqualByComparingTo("20.00");
        assertThat(one(JAN).platformDiscounts()).isEqualByComparingTo(stored);
    }

    @Test
    void allCostsPerOrderingCustomer() {
        paidOrder(token, IN_JAN);
        paidOrder(secondBuyerToken(), IN_JAN);
        BusinessEntry e = new BusinessEntry();
        e.setType(EntryType.COST);
        e.setCategory(EntryCategory.HOSTING);
        e.setSupplier("Hetzner");
        e.setEntryDate(JAN.atDay(1));
        e.setCountingMonth(JAN.atDay(1));
        e.setAmount(new BigDecimal("200.00"));
        e.setVatTreatment(VatTreatment.NO_VAT);
        e.setVatRate(BigDecimal.ZERO);
        e.setVatAmount(BigDecimal.ZERO);
        e.setCountedAmount(new BigDecimal("200.00"));
        e.setCreatedAt(LocalDateTime.now());
        e.setUpdatedAt(LocalDateTime.now());
        e.setCreatedBy("t");
        entries.save(e);

        MonthOverview m = one(JAN);
        assertThat(m.orderingCustomers()).isEqualTo(2);
        assertThat(m.allCostsPerOrderingCustomer()).isEqualByComparingTo("100.00");
    }

    @Test
    void platformDiscountsCountedInMonthOfFirstPayment() {
        seedAdmin();
        var created = createAdminDiscount(login("admin@it.local", "Admin123!"),
                Map.of("code", "TESTADMIN10", "percent", 0.10));
        assertThat(created.getStatusCode().value()).isEqualTo(201);
        long id = orderId(postOrder(token, "TESTADMIN10", List.of(item(listing, 1))));
        confirmPaid(id);
        backdateLedger(id, IN_JAN);

        BigDecimal stored = jdbc.queryForObject("SELECT platform_discount_amount FROM orders WHERE id = ?",
                BigDecimal.class, id);
        assertThat(stored).isEqualByComparingTo("10.00");
        assertThat(one(JAN).platformDiscounts()).isEqualByComparingTo(stored);
        assertThat(one(FEB).platformDiscounts()).isEqualByComparingTo("0");
    }

    @Test
    void canStillChange_trueForRecentMonth_falseForOldMonthWithoutReturns() {
        paidOrder(token, LocalDateTime.now().minusMonths(6));
        YearMonth old = BerlinMonths.current().minusMonths(6);
        assertThat(one(old).canStillChange()).isFalse();
        assertThat(one(BerlinMonths.current()).canStillChange()).isTrue();
    }

    private boolean oldMonthCanChange(String status, String refundState, boolean exclude) {
        long o = paidOrder(token, LocalDateTime.now().minusMonths(6));
        jdbc.update("INSERT INTO returns (return_number, order_id, user_id, brand_partner_id, status, refund_state, "
                        + "requested_at) VALUES ('RET-T8', ?, (SELECT user_id FROM customers LIMIT 1), "
                        + "(SELECT id FROM brand_partners LIMIT 1), ?, ?, now())", o, status, refundState);
        if (exclude) {
            jdbc.update("INSERT INTO excluded_orders (order_id, excluded_at, excluded_by, reason) "
                    + "VALUES (?, now(), 'admin', 'test')", o);
        }
        return one(BerlinMonths.current().minusMonths(6)).canStillChange();
    }

    @Test
    void canStillChange_trueForOldMonthWithOpenReturn() {
        assertThat(oldMonthCanChange("REQUESTED", null, false)).isTrue();
    }

    @Test
    void canStillChange_trueForApprovedReturn() {
        assertThat(oldMonthCanChange("APPROVED", null, false)).isTrue();
    }

    @Test
    void canStillChange_trueForReceivedReturn() {
        assertThat(oldMonthCanChange("RECEIVED", null, false)).isTrue();
    }

    @Test
    void canStillChange_trueForPendingRefundEvenWhenStatusRefunded() {
        assertThat(oldMonthCanChange("REFUNDED", "PENDING", false)).isTrue();
    }

    @Test
    void canStillChange_falseForFullyRefundedReturn() {
        assertThat(oldMonthCanChange("REFUNDED", "REFUNDED", false)).isFalse();
    }

    @Test
    void canStillChange_falseWhenOnlyAnExcludedOrderHasOpenReturn() {
        assertThat(oldMonthCanChange("REQUESTED", null, true)).isFalse();
    }
}
