package com.enunas.backend.business.report;

import com.enunas.backend.business.shared.BerlinMonths;
import com.enunas.backend.business.AbstractBusinessIntegrationTest;
import com.enunas.backend.business.entry.BusinessEntry;
import com.enunas.backend.business.entry.BusinessEntryRepository;
import com.enunas.backend.business.entry.EntryCategory;
import com.enunas.backend.business.entry.EntryType;
import com.enunas.backend.business.entry.VatTreatment;
import com.enunas.backend.business.recurring.RecurringCostService;
import com.enunas.backend.business.recurring.dto.RecurringCostRequest;
import com.enunas.backend.business.report.dto.MonthOverview;
import com.enunas.backend.business.report.dto.TotalsResponse;
import com.enunas.backend.customer.Customer;
import com.enunas.backend.user.Role;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.HttpEntity;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatus;

import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.time.YearMonth;
import java.util.List;
import java.util.function.Function;

import static org.assertj.core.api.Assertions.assertThat;

class TotalsIntegrationTest extends AbstractBusinessIntegrationTest {

    static final YearMonth JAN = YearMonth.of(2026, 1);
    static final YearMonth FEB = YearMonth.of(2026, 2);
    static final LocalDateTime IN_JAN = LocalDateTime.parse("2026-01-10T12:00");
    static final LocalDateTime IN_FEB = LocalDateTime.parse("2026-02-10T12:00");

    @Autowired TotalsService totals;
    @Autowired OverviewService overview;
    @Autowired BusinessEntryRepository entries;
    @Autowired RecurringCostService recurring;

    String token;
    long listing;

    @BeforeEach
    void setUp() {
        seedCustomer();
        BrandFixture acme = seedBrand("Acme", "acme", "0.15");
        listing = seedListing(acme.brand(), acme.user(), "119.00", 50);
        token = login("customer@it.local", "Customer123!");
    }

    private long paidOrder(String buyerToken, LocalDateTime utc) {
        long id = orderId(postOrder(buyerToken, null, List.of(item(listing, 1))));
        confirmPaid(id);
        backdateLedger(id, utc);
        return id;
    }

    private String secondBuyerToken() {
        var u = seedUser("second@it.local", "Customer123!", Role.CUSTOMER);
        customerRepository.save(Customer.builder().user(u).build());
        return login("second@it.local", "Customer123!");
    }

    private void entry(EntryType type, EntryCategory cat, YearMonth month, String amount) {
        BusinessEntry e = new BusinessEntry();
        e.setType(type);
        e.setCategory(cat);
        e.setSupplier("Hetzner");
        e.setEntryDate(month.atDay(1));
        e.setCountingMonth(month.atDay(1));
        e.setAmount(new BigDecimal(amount));
        e.setVatTreatment(VatTreatment.NO_VAT);
        e.setVatRate(BigDecimal.ZERO);
        e.setVatAmount(BigDecimal.ZERO);
        e.setCountedAmount(new BigDecimal(amount));
        e.setCreatedAt(LocalDateTime.now());
        e.setUpdatedAt(LocalDateTime.now());
        e.setCreatedBy("t");
        entries.save(e);
    }

    private BigDecimal sum(List<MonthOverview> months, Function<MonthOverview, BigDecimal> f) {
        return months.stream().map(f).reduce(BigDecimal.ZERO, BigDecimal::add);
    }

    @Test
    void emptyDatabase_zerosAndNullStart() {
        TotalsResponse t = totals.totals();
        assertThat(t.start()).isNull();
        assertThat(t.through()).isEqualTo(BerlinMonths.current().toString());
        assertThat(t.leftOver()).isEqualByComparingTo("0");
        assertThat(t.sales()).isEqualByComparingTo("0");
        assertThat(t.allCosts()).isEqualByComparingTo("0");
        assertThat(t.roasOnSales()).isNull();
        assertThat(t.costPerNewCustomer()).isNull();
        assertThat(t.allCostsPerOrderingCustomer()).isNull();
        assertThat(t.newCustomers()).isZero();
        assertThat(t.monthsWithoutCosts()).isEmpty();
        assertThat(t.openPaymentAlerts()).isZero();
    }

    @Test
    void totalsEqualSumOfMonths() {
        paidOrder(token, IN_JAN);
        paidOrder(token, IN_FEB);
        entry(EntryType.COST, EntryCategory.HOSTING, JAN, "200.00");
        entry(EntryType.COST, EntryCategory.ADS, FEB, "50.00");
        entry(EntryType.INCOME, EntryCategory.OTHER, FEB, "10.00");

        TotalsResponse t = totals.totals();
        List<MonthOverview> months = overview.months(JAN, BerlinMonths.current());
        assertThat(t.start()).isEqualTo("2026-01");
        assertThat(t.sales()).isEqualByComparingTo(sum(months, MonthOverview::sales)).isPositive();
        assertThat(t.commission()).isEqualByComparingTo(sum(months, MonthOverview::commission)).isPositive();
        assertThat(t.allCosts()).isEqualByComparingTo(sum(months, MonthOverview::allCosts));
        assertThat(t.otherIncome()).isEqualByComparingTo("10.00");
        assertThat(t.leftOver()).isEqualByComparingTo(sum(months, MonthOverview::leftOver));
        assertThat(t.marketingSpend()).isEqualByComparingTo("50.00");
    }

    @Test
    void customerCountsAreDistinctOverWholeRange() {
        paidOrder(token, IN_JAN);
        paidOrder(token, IN_FEB);
        paidOrder(secondBuyerToken(), IN_FEB);
        TotalsResponse t = totals.totals();
        assertThat(t.orderingCustomers()).isEqualTo(2);
        assertThat(t.newCustomers()).isEqualTo(2);
        entry(EntryType.COST, EntryCategory.ADS, JAN, "100.00");
        assertThat(totals.totals().costPerNewCustomer()).isEqualByComparingTo("50.00");
    }

    @Test
    void legacyCommissionIsSeparateAndNotInLeftOver() {
        long o = paidOrder(token, IN_JAN);
        BigDecimal before = totals.totals().leftOver();
        BigDecimal rowCommission = jdbc.queryForObject("SELECT commission_net FROM ledger_entries "
                + "WHERE id = (SELECT min(id) FROM ledger_entries WHERE order_id = ? AND entry_type = 'ORDER_PAYMENT')",
                BigDecimal.class, o);
        updateLedger("UPDATE ledger_entries SET commission_net = NULL, platform_fee = 18.00 "
                + "WHERE id = (SELECT min(id) FROM ledger_entries WHERE order_id = ? AND entry_type = 'ORDER_PAYMENT')", o);
        TotalsResponse t = totals.totals();
        assertThat(t.legacyCommissionGross()).isEqualByComparingTo("18.00");
        assertThat(t.leftOver()).isEqualByComparingTo(before.subtract(rowCommission));
        assertThat(t.leftOver()).isEqualByComparingTo(sum(overview.months(JAN, BerlinMonths.current()), MonthOverview::leftOver));
    }

    @Test
    void unrecoveredBrandDebtIsShownNotSubtracted() {
        paidOrder(token, IN_JAN);
        BigDecimal before = totals.totals().leftOver();
        jdbc.update("UPDATE brand_economics SET outstanding_debt = 30.00");
        TotalsResponse t = totals.totals();
        assertThat(t.unrecoveredBrandDebt()).isEqualByComparingTo("30.00");
        assertThat(t.leftOver()).isEqualByComparingTo(before);
    }

    @Test
    void listsMonthsWithoutCosts() {
        paidOrder(token, IN_JAN);
        paidOrder(token, IN_FEB);
        entry(EntryType.COST, EntryCategory.HOSTING, JAN, "20.00");
        TotalsResponse t = totals.totals();
        YearMonth current = BerlinMonths.current();
        List<String> expected = BerlinMonths.range(JAN, current.minusMonths(1)).stream()
                .filter(m -> !m.equals(JAN)).map(YearMonth::toString).toList();
        assertThat(t.monthsWithoutCosts()).containsExactlyElementsOf(expected)
                .doesNotContain(current.toString());
        assertThat(t.monthsWithMollieFeesMissing()).contains("2026-01", "2026-02");
    }

    @Test
    void startUsesEarliestOfLedgerEntryAndRecurring() {
        paidOrder(token, IN_FEB);
        assertThat(totals.totals().start()).isEqualTo("2026-02");
        entry(EntryType.COST, EntryCategory.HOSTING, JAN, "20.00");
        assertThat(totals.totals().start()).isEqualTo("2026-01");
        recurring.create(new RecurringCostRequest("Vercel", EntryCategory.SOFTWARE, new BigDecimal("20.00"),
                VatTreatment.NO_VAT, null, null, null, "plan", YearMonth.of(2025, 11), null, null), "admin@it.local");
        assertThat(totals.totals().start()).isEqualTo("2025-11");
    }

    @Test
    void inactiveOldTemplate_doesNotMoveStart() {
        recurring.create(new RecurringCostRequest("Old", EntryCategory.SOFTWARE, new BigDecimal("20.00"),
                VatTreatment.NO_VAT, null, null, null, "plan", YearMonth.of(2020, 1), null, false), "admin@it.local");
        paidOrder(token, IN_FEB);
        assertThat(totals.totals().start()).isEqualTo("2026-02");
    }

    @Test
    void excludedOnlyEarliestOrder_doesNotMoveStart() {
        long first = paidOrder(token, IN_JAN);
        paidOrder(token, IN_FEB);
        jdbc.update("INSERT INTO excluded_orders (order_id, excluded_at, excluded_by, reason) "
                + "VALUES (?, now(), 'admin', 'test')", first);
        assertThat(totals.totals().start()).isEqualTo("2026-02");
    }

    @Test
    void futureOnlyRecurringCost_clampsRangeAndKeepsRealStart() {
        YearMonth future = BerlinMonths.current().plusMonths(2);
        recurring.create(new RecurringCostRequest("Vercel", EntryCategory.SOFTWARE, new BigDecimal("20.00"),
                VatTreatment.NO_VAT, null, null, null, "plan", future, null, null), "admin@it.local");
        TotalsResponse t = totals.totals();
        assertThat(t.start()).isEqualTo(future.toString());
        assertThat(t.through()).isEqualTo(BerlinMonths.current().toString());
        assertThat(t.allCosts()).isEqualByComparingTo("0");
        assertThat(t.monthsWithoutCosts()).isEmpty();   // only the running month is in range
    }

    @Test
    void openPaymentAlertsCountsUnresolvedOnly() {
        long o = paidOrder(token, IN_JAN);
        jdbc.update("INSERT INTO payment_alerts (order_id, type, provider_reference, amount, detected_at) "
                + "VALUES (?, 'CHARGEBACK', 'chb_1', 10.00, now())", o);
        jdbc.update("INSERT INTO payment_alerts (order_id, type, provider_reference, amount, detected_at, resolved_at) "
                + "VALUES (?, 'CHARGEBACK', 'chb_2', 10.00, now(), now())", o);
        assertThat(totals.totals().openPaymentAlerts()).isEqualTo(1);
    }

    @Test
    void totalsEndpoint_adminOnly() {
        paidOrder(token, IN_JAN);
        var ok = rest.exchange("/admin/business/totals", HttpMethod.GET, admin(null), TotalsResponse.class);
        assertThat(ok.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(ok.getBody().start()).isEqualTo("2026-01");
        var denied = rest.exchange("/admin/business/totals", HttpMethod.GET,
                new HttpEntity<>(auth(token)), String.class);
        assertThat(denied.getStatusCode()).isEqualTo(HttpStatus.FORBIDDEN);
    }
}
