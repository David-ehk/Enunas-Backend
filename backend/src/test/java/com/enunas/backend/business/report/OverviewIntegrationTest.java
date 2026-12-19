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
import com.enunas.backend.business.report.dto.BrandMonth;
import com.enunas.backend.business.report.dto.MonthOverview;
import com.enunas.backend.business.report.dto.OverviewResponse;
import com.enunas.backend.settlement.accounting.SettlementAccountingInput;
import com.enunas.backend.settlement.accounting.SettlementAccountingInputRepository;
import com.enunas.backend.settlement.accounting.SettlementAccountingReportService;
import com.enunas.backend.settlement.accounting.dto.BrandAccountingBreakdownDto;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.HttpEntity;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.YearMonth;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class OverviewIntegrationTest extends AbstractBusinessIntegrationTest {

    static final YearMonth JAN = YearMonth.of(2026, 1);
    static final YearMonth FEB = YearMonth.of(2026, 2);

    @Autowired OverviewService overview;
    @Autowired BusinessEntryRepository entries;
    @Autowired RecurringCostService recurring;
    @Autowired SettlementAccountingInputRepository mollieInputs;
    @Autowired SettlementAccountingReportService settlementReport;

    String token;
    BrandFixture acme, zeta;
    long acmeListing, zetaListing;

    @BeforeEach
    void setUp() {
        seedCustomer();
        acme = seedBrand("Acme", "acme", "0.15");
        zeta = seedBrand("Zeta", "zeta", "0.20");
        acmeListing = seedListing(acme.brand(), acme.user(), "100.00", 20);
        zetaListing = seedListing(zeta.brand(), zeta.user(), "50.00", 20);
        token = login("customer@it.local", "Customer123!");
    }

    private long paidOrder(LocalDateTime utc, long... listings) {
        var items = new java.util.ArrayList<Map<String, Object>>();
        for (long l : listings) items.add(item(l, 1));
        long id = orderId(postOrder(token, null, items));
        confirmPaid(id);
        if (utc != null) backdateLedger(id, utc);
        return id;
    }

    private void entry(EntryType type, EntryCategory cat, String supplier, YearMonth m, String counted) {
        BusinessEntry e = new BusinessEntry();
        e.setType(type);
        e.setCategory(cat);
        e.setSupplier(supplier);
        e.setEntryDate(m.atDay(1));
        e.setCountingMonth(m.atDay(1));
        e.setAmount(new BigDecimal(counted));
        e.setVatTreatment(VatTreatment.NO_VAT);
        e.setVatRate(BigDecimal.ZERO);
        e.setVatAmount(BigDecimal.ZERO);
        e.setCountedAmount(new BigDecimal(counted));
        e.setCreatedAt(LocalDateTime.now());
        e.setUpdatedAt(LocalDateTime.now());
        e.setCreatedBy("t");
        entries.save(e);
    }

    private void mollieFee(YearMonth m, String fee) {
        mollieInputs.save(SettlementAccountingInput.builder().period(m.toString()).mollieFees(new BigDecimal(fee))
                .enteredByAdminEmail("t").enteredAt(LocalDateTime.now()).updatedAt(LocalDateTime.now()).build());
    }

    private MonthOverview one(YearMonth m) {
        return overview.months(m, m).get(0);
    }

    private BigDecimal ledgerCommission(long orderId) {
        return jdbc.queryForObject("SELECT COALESCE(SUM(commission_net),0) FROM ledger_entries WHERE order_id=?",
                BigDecimal.class, orderId);
    }

    private void cancelThroughRealPath(long orderId) {
        var resp = rest.exchange("/admin/orders/" + orderId + "/cancel", HttpMethod.POST,
                admin(Map.of("reason", "CUSTOMER_REQUEST")), Map.class);
        assertThat(resp.getStatusCode().is2xxSuccessful()).as("cancel: %s", resp.getBody()).isTrue();
    }

    @Test
    void leftOverIsCommissionPlusIncomeMinusCosts() {
        long o = paidOrder(LocalDateTime.parse("2026-01-10T12:00"), acmeListing);
        entry(EntryType.COST, EntryCategory.HOSTING, "Hetzner", JAN, "100.00");
        entry(EntryType.INCOME, EntryCategory.GRANT, "Fund", JAN, "40.00");

        MonthOverview m = one(JAN);
        BigDecimal commission = ledgerCommission(o);
        assertThat(commission).isPositive();
        assertThat(m.commission()).isEqualByComparingTo(commission);
        assertThat(m.otherIncome()).isEqualByComparingTo("40.00");
        assertThat(m.allCosts()).isEqualByComparingTo("100.00");
        assertThat(m.leftOver()).isEqualByComparingTo(commission.add(new BigDecimal("40.00")).subtract(new BigDecimal("100.00")));
        assertThat(m.orders()).isEqualTo(1);
    }

    @Test
    void voidedEntriesCountNowhere() {
        entry(EntryType.COST, EntryCategory.HOSTING, "Hetzner", JAN, "100.00");
        jdbc.update("UPDATE business_entries SET voided_at = now(), voided_by = 'a', void_reason = 'x'");
        assertThat(one(JAN).allCosts()).isEqualByComparingTo("0");
    }

    @Test
    void roasIsNullWithoutMarketingSpend() {
        paidOrder(LocalDateTime.parse("2026-01-10T12:00"), acmeListing);
        MonthOverview m = one(JAN);
        assertThat(m.marketingSpend()).isEqualByComparingTo("0");
        assertThat(m.roasOnSales()).isNull();
        assertThat(m.roasOnCommission()).isNull();
    }

    @Test
    void roasUsesAdsAndCreatorsOnly() {
        paidOrder(LocalDateTime.parse("2026-01-10T12:00"), acmeListing);
        entry(EntryType.COST, EntryCategory.ADS, "Meta", JAN, "20.00");
        entry(EntryType.COST, EntryCategory.CREATORS, "Creator", JAN, "30.00");
        entry(EntryType.COST, EntryCategory.HOSTING, "Hetzner", JAN, "500.00");

        MonthOverview m = one(JAN);
        assertThat(m.marketingSpend()).isEqualByComparingTo("50.00");
        assertThat(m.roasOnSales()).isEqualByComparingTo(m.sales().divide(new BigDecimal("50.00"), 2, java.math.RoundingMode.HALF_UP));
        assertThat(m.roasOnCommission()).isEqualByComparingTo(m.commission().divide(new BigDecimal("50.00"), 2, java.math.RoundingMode.HALF_UP));
        assertThat(m.allCosts()).isEqualByComparingTo("550.00");
        assertThat(m.costsByCategory()).hasSize(3);
        assertThat(m.costsBySupplier()).extracting(s -> s.supplier()).contains("Hetzner", "Meta", "Creator");
        assertThat(m.costsBySupplier().get(0).supplier()).isEqualTo("Hetzner");
    }

    @Test
    void expectedItemsCountInCostsAndUnconfirmed() {
        YearMonth now = BerlinMonths.current();
        recurring.create(new RecurringCostRequest("Vercel", EntryCategory.SOFTWARE, new BigDecimal("20.00"),
                VatTreatment.NO_VAT, null, null, null, "plan", now.minusMonths(1), null, null), "admin@it.local");

        MonthOverview m = one(now);
        assertThat(m.expectedItems()).hasSize(1);
        assertThat(m.unconfirmed()).isEqualByComparingTo("20.00");
        assertThat(m.allCosts()).isEqualByComparingTo("20.00");
        assertThat(m.costsByCategory()).hasSize(1);
        assertThat(m.inProgress()).isTrue();
    }

    @Test
    void mollieFeeIsAddedToCostsAndMissingFlagWhenAbsent() {
        long o = paidOrder(LocalDateTime.parse("2026-01-10T12:00"), acmeListing);
        MonthOverview missing = one(JAN);
        assertThat(missing.mollieFeesMissing()).isTrue();
        assertThat(missing.mollieFees()).isNull();
        assertThat(missing.moneyPerOrder()).isNull();
        assertThat(missing.allCosts()).isEqualByComparingTo("0");

        mollieFee(JAN, "3.57");
        MonthOverview entered = one(JAN);
        assertThat(entered.mollieFeesMissing()).isFalse();
        assertThat(entered.mollieFees()).isEqualByComparingTo("3.57");
        assertThat(entered.allCosts()).isEqualByComparingTo("3.57");
        assertThat(entered.leftOver()).isEqualByComparingTo(ledgerCommission(o).subtract(new BigDecimal("3.57")));
    }

    @Test
    void runningMonthNeverFlagsMissingFees() {
        paidOrder(null, acmeListing);
        MonthOverview m = one(BerlinMonths.current());
        assertThat(m.inProgress()).isTrue();
        assertThat(m.sales()).isPositive();
        assertThat(m.mollieFeesMissing()).isFalse();
        assertThat(m.moneyPerOrder()).isNull();
    }

    @Test
    void moneyPerOrder_commissionMinusMollieFeePerOrder() {
        long o1 = paidOrder(LocalDateTime.parse("2026-01-10T12:00"), acmeListing);
        long o2 = paidOrder(LocalDateTime.parse("2026-01-11T12:00"), zetaListing);
        mollieFee(JAN, "4.00");
        BigDecimal commission = ledgerCommission(o1).add(ledgerCommission(o2));
        BigDecimal expected = commission.divide(new BigDecimal("2"), 10, java.math.RoundingMode.HALF_UP)
                .subtract(new BigDecimal("2.00")).setScale(2, java.math.RoundingMode.HALF_UP);
        assertThat(one(JAN).moneyPerOrder()).isEqualByComparingTo(expected);
    }

    @Test
    void multiBrandOrderCountsOnceInMonthOrders() {
        paidOrder(LocalDateTime.parse("2026-01-10T12:00"), acmeListing, zetaListing);
        MonthOverview m = one(JAN);
        assertThat(m.orders()).isEqualTo(1);
        assertThat(m.brands()).hasSize(2).allMatch(b -> b.orders() == 1);
    }

    @Test
    void emptyDatabase_zerosAndNullRatios() {
        jdbc.execute("TRUNCATE TABLE ledger_entries");
        OverviewResponse r = overview.overview(JAN, FEB);
        assertThat(r.months()).hasSize(2);
        for (MonthOverview m : r.months()) {
            assertThat(m.sales()).isEqualByComparingTo("0");
            assertThat(m.commission()).isEqualByComparingTo("0");
            assertThat(m.allCosts()).isEqualByComparingTo("0");
            assertThat(m.leftOver()).isEqualByComparingTo("0");
            assertThat(m.orders()).isZero();
            assertThat(m.roasOnSales()).isNull();
            assertThat(m.returnRate()).isNull();
            assertThat(m.moneyPerOrder()).isNull();
            assertThat(m.commissionRate()).isNull();
            assertThat(m.costPerNewCustomer()).isNull();
            assertThat(m.allCostsPerOrderingCustomer()).isNull();
            assertThat(m.mollieFeesMissing()).isFalse();
            assertThat(m.brands()).isEmpty();
        }
        assertThat(r.breakEven().fixedCosts()).isEqualByComparingTo("0");
    }

    @Test
    void refundOnlyMonth_negativeSalesRatiosDefined() {
        long o = paidOrder(LocalDateTime.parse("2026-01-10T12:00"), acmeListing);
        cancelThroughRealPath(o);
        updateLedger("UPDATE ledger_entries SET created_at = ? WHERE entry_type = 'REFUND_REVERSAL' AND order_id = ?",
                LocalDateTime.parse("2026-02-03T12:00"), o);

        MonthOverview feb = one(FEB);
        assertThat(feb.sales()).isNegative();
        assertThat(feb.orders()).isZero();
        assertThat(feb.returnRate()).isNull();
        assertThat(feb.commissionRate()).isNull();
        assertThat(feb.moneyPerOrder()).isNull();
        assertThat(feb.brands()).hasSize(1);
        assertThat(feb.brands().get(0).returnRate()).isNull();
        assertThat(feb.brands().get(0).refunds()).isNegative();
    }

    @Test
    void returnRateIsRefundOverGrossBeforeRefunds() {
        long o = paidOrder(LocalDateTime.parse("2026-01-10T12:00"), acmeListing);
        cancelThroughRealPath(o);
        // a partial refund of 25 %; the payout takes the rest so the row still adds up (V57)
        updateLedger("UPDATE ledger_entries SET total_amount = total_amount * 0.25, "
                + "brand_payout = total_amount * 0.25 - commission_net - COALESCE(commission_vat, 0) "
                + "WHERE entry_type = 'REFUND_REVERSAL' AND order_id = ?", o);
        updateLedger("UPDATE ledger_entries SET created_at = ? WHERE order_id = ?", LocalDateTime.parse("2026-01-12T12:00"), o);

        MonthOverview m = one(JAN);
        assertThat(m.returnRate()).isEqualByComparingTo("0.2500");
        assertThat(m.brands().get(0).returnRate()).isEqualByComparingTo("0.2500");
    }

    @Test
    void perBrandBreakdownMatchesSettlementReport() {
        paidOrder(LocalDateTime.parse("2026-01-10T12:00"), acmeListing, zetaListing);
        paidOrder(LocalDateTime.parse("2026-01-11T12:00"), zetaListing);

        List<BrandMonth> brands = one(JAN).brands();
        List<BrandAccountingBreakdownDto> report = settlementReport.generateReport("SET-2026-01").getBrands();
        assertThat(brands).hasSize(report.size()).isNotEmpty();
        for (BrandAccountingBreakdownDto r : report) {
            BrandMonth b = brands.stream().filter(x -> x.brandId().equals(r.getBrandId())).findFirst().orElseThrow();
            assertThat(b.commission()).isEqualByComparingTo(r.getCommissionNet());
        }
    }

    @Test
    void breakEven_usesCurrentMonthRecurringCosts() {
        YearMonth now = BerlinMonths.current();
        recurring.create(new RecurringCostRequest("Vercel", EntryCategory.SOFTWARE, new BigDecimal("100.00"),
                VatTreatment.NO_VAT, null, null, null, null, now, null, null), "admin@it.local");

        var be = overview.overview(JAN, JAN).breakEven();   // current month even outside the range
        assertThat(be.month()).isEqualTo(now.toString());
        assertThat(be.fixedCosts()).isEqualByComparingTo("100.00");
        assertThat(be.recurringOtherIncome()).isEqualByComparingTo("0");
        assertThat(be.commissionNeeded()).isEqualByComparingTo("100.00");
        assertThat(be.effectiveCommissionRate()).isEqualByComparingTo("0.1800");
        assertThat(be.salesNeeded()).isEqualByComparingTo("555.56");
    }

    private com.enunas.backend.business.recurring.RecurringCost template(EntryCategory cat, VatTreatment vat,
            String amount, String rate, String channel, YearMonth first) {
        return recurring.create(new RecurringCostRequest("Sup-" + cat, cat, new BigDecimal(amount), vat,
                rate == null ? null : new BigDecimal(rate), channel, null, null, first, null, null), "admin@it.local");
    }

    @Test
    void expectedGermanVatItemCountsNetInCostsAndMarketingOnlyForAdsCreators() {
        YearMonth now = BerlinMonths.current();
        template(EntryCategory.HOSTING, VatTreatment.GERMAN_VAT, "119.00", "19", null, now);
        MonthOverview hosting = one(now);
        assertThat(hosting.expectedItems().get(0).countedAmount()).isEqualByComparingTo("100.00");
        assertThat(hosting.unconfirmed()).isEqualByComparingTo("100.00");
        assertThat(hosting.allCosts()).isEqualByComparingTo("100.00");
        assertThat(hosting.marketingSpend()).isEqualByComparingTo("0");

        template(EntryCategory.ADS, VatTreatment.NO_VAT, "30.00", null, "meta", now);
        template(EntryCategory.CREATORS, VatTreatment.NO_VAT, "20.00", null, "tiktok", now);
        MonthOverview m = one(now);
        assertThat(m.marketingSpend()).isEqualByComparingTo("50.00");
        assertThat(m.allCosts()).isEqualByComparingTo("150.00");
        assertThat(m.unconfirmed()).isEqualByComparingTo("150.00");
    }

    @Test
    void confirmedRecurringCostReplacesExpectedItemWithoutDoubleCount() {
        YearMonth now = BerlinMonths.current();
        var rc = template(EntryCategory.HOSTING, VatTreatment.NO_VAT, "100.00", null, null, now);
        recurring.confirm(rc.getId(), new com.enunas.backend.business.recurring.dto.ConfirmRequest(now,
                new BigDecimal("90.00"), null, null, null, null), "admin@it.local");

        MonthOverview m = one(now);
        assertThat(m.expectedItems()).isEmpty();
        assertThat(m.unconfirmed()).isEqualByComparingTo("0");
        assertThat(m.allCosts()).isEqualByComparingTo("90.00");
        assertThat(m.costsByCategory()).hasSize(1);
    }

    @Test
    void breakEvenFixedCostsIncludeConfirmedAndExpectedRecurring() {
        YearMonth now = BerlinMonths.current();
        var confirmed = template(EntryCategory.HOSTING, VatTreatment.NO_VAT, "100.00", null, null, now);
        template(EntryCategory.SOFTWARE, VatTreatment.NO_VAT, "40.00", null, null, now);
        recurring.confirm(confirmed.getId(), new com.enunas.backend.business.recurring.dto.ConfirmRequest(now,
                new BigDecimal("90.00"), null, null, null, null), "admin@it.local");
        entry(EntryType.COST, EntryCategory.HOSTING, "Manual", now, "500.00");   // not recurring: excluded

        var be = overview.overview(now, now).breakEven();
        assertThat(be.fixedCosts()).isEqualByComparingTo("130.00");
        assertThat(be.commissionNeeded()).isEqualByComparingTo("130.00");
    }

    @Test
    void mollieFeesRaiseCostsButNotMarketing_rowOnlyWhenPositive() {
        entry(EntryType.COST, EntryCategory.ADS, "Meta", JAN, "20.00");
        mollieFee(JAN, "5.00");
        mollieFee(FEB, "0.00");
        MonthOverview jan = one(JAN);
        assertThat(jan.allCosts()).isEqualByComparingTo("25.00");
        assertThat(jan.marketingSpend()).isEqualByComparingTo("20.00");
        assertThat(jan.costsByCategory()).extracting(c -> c.category())
                .contains(OverviewService.MOLLIE_FEES_CATEGORY);
        MonthOverview feb = one(FEB);
        assertThat(feb.mollieFees()).isEqualByComparingTo("0");
        assertThat(feb.costsByCategory()).extracting(c -> c.category())
                .doesNotContain(OverviewService.MOLLIE_FEES_CATEGORY);
        assertThat(one(YearMonth.of(2026, 3)).costsByCategory()).isEmpty();
    }

    @Test
    void rangeLongerThan24Months_badRequest() {
        assertThatThrownBy(() -> overview.overview(YearMonth.of(2024, 1), YearMonth.of(2026, 1)))
                .isInstanceOf(IllegalArgumentException.class);
        assertThat(overview.overview(YearMonth.of(2024, 2), YearMonth.of(2026, 1)).months()).hasSize(24);
        assertThat(overview.months(YearMonth.of(2023, 1), YearMonth.of(2026, 1))).hasSize(37);
    }

    @Test
    void fromAfterTo_badRequest() {
        assertThatThrownBy(() -> overview.overview(FEB, JAN)).isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void overviewEndpoint_returnsJson_adminOnly() {
        ResponseEntity<String> ok = rest.exchange("/admin/business/overview?from=2026-01&to=2026-02", HttpMethod.GET,
                admin(null), String.class);
        assertThat(ok.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(ok.getBody()).contains("\"months\"").contains("\"2026-01\"").contains("breakEven");

        ResponseEntity<String> forbidden = rest.exchange("/admin/business/overview?from=2026-01&to=2026-02",
                HttpMethod.GET, new HttpEntity<>(auth(token)), String.class);
        assertThat(forbidden.getStatusCode()).isEqualTo(HttpStatus.FORBIDDEN);

        ResponseEntity<String> bad = rest.exchange("/admin/business/overview?from=2023-01&to=2026-01", HttpMethod.GET,
                admin(null), String.class);
        assertThat(bad.getStatusCode()).isEqualTo(HttpStatus.BAD_REQUEST);
    }
}
