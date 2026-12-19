package com.enunas.backend.business.report;

import com.enunas.backend.business.AbstractBusinessIntegrationTest;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;

import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.time.YearMonth;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

class LedgerFiguresIntegrationTest extends AbstractBusinessIntegrationTest {

    static final YearMonth JAN = YearMonth.of(2026, 1);
    static final YearMonth FEB = YearMonth.of(2026, 2);

    @Autowired LedgerFigures figures;

    String token;
    BrandFixture acme, zeta;
    long acmeListing, zetaListing;

    @BeforeEach
    void setUp() {
        seedCustomer();
        acme = seedBrand("Acme", "acme", "0.15");
        zeta = seedBrand("Zeta", "zeta", "0.20");
        acmeListing = seedListing(acme.brand(), acme.user(), "20.00", 20);
        zetaListing = seedListing(zeta.brand(), zeta.user(), "50.00", 20);
        token = login("customer@it.local", "Customer123!");
    }

    private long paidOrder(LocalDateTime utc, Object... listingQty) {
        var items = new java.util.ArrayList<java.util.Map<String, Object>>();
        for (int i = 0; i < listingQty.length; i += 2) items.add(item((Long) listingQty[i], (Integer) listingQty[i + 1]));
        long id = orderId(postOrder(token, null, items));
        confirmPaid(id);
        backdateLedger(id, utc);
        return id;
    }

    private MonthBrandFigures row(List<MonthBrandFigures> rows, YearMonth m, String brand) {
        return rows.stream().filter(r -> r.month().equals(m) && r.brandName().equals(brand)).findFirst().orElseThrow();
    }

    private BigDecimal sumLedger(String col, long orderId, long brandId) {
        return jdbc.queryForObject("SELECT COALESCE(SUM(" + col + "),0) FROM ledger_entries WHERE order_id=? "
                + "AND brand_partner_id=? AND entry_type IN ('ORDER_PAYMENT','SHIPPING_REVENUE')",
                BigDecimal.class, orderId, brandId);
    }

    @Test
    void salesAndCommissionPerBrandAndMonth() {
        long o1 = paidOrder(LocalDateTime.parse("2026-01-10T12:00"), acmeListing, 2);   // two units, one order
        long o2 = paidOrder(LocalDateTime.parse("2026-01-11T12:00"), acmeListing, 1, zetaListing, 1);
        long o3 = paidOrder(LocalDateTime.parse("2026-02-05T12:00"), zetaListing, 1);

        var rows = figures.salesByMonthAndBrand(JAN, FEB);

        MonthBrandFigures acmeJan = row(rows, JAN, "Acme");
        assertThat(acmeJan.orders()).isEqualTo(2);
        BigDecimal expectedGross = sumLedger("total_amount", o1, acme.brand().getId())
                .add(sumLedger("total_amount", o2, acme.brand().getId()));
        assertThat(acmeJan.grossSales()).isEqualByComparingTo(expectedGross);
        assertThat(acmeJan.grossSales()).isGreaterThan(BigDecimal.ZERO);
        assertThat(acmeJan.refunds()).isEqualByComparingTo("0");
        assertThat(acmeJan.sales()).isEqualByComparingTo(expectedGross);
        BigDecimal expectedComm = sumLedger("commission_net", o1, acme.brand().getId())
                .add(sumLedger("commission_net", o2, acme.brand().getId()));
        assertThat(acmeJan.commission()).isEqualByComparingTo(expectedComm);
        assertThat(acmeJan.commission()).isGreaterThan(BigDecimal.ZERO);

        assertThat(row(rows, JAN, "Zeta").orders()).isEqualTo(1);
        assertThat(row(rows, FEB, "Zeta").orders()).isEqualTo(1);
        assertThat(rows).noneMatch(r -> r.month().equals(FEB) && r.brandName().equals("Acme"));
        assertThat(o3).isPositive();
    }

    private void cancelThroughRealPath(long orderId) {
        var resp = rest.exchange("/admin/orders/" + orderId + "/cancel", org.springframework.http.HttpMethod.POST,
                admin(java.util.Map.of("reason", "CUSTOMER_REQUEST")), java.util.Map.class);
        assertThat(resp.getStatusCode().is2xxSuccessful()).as("cancel: %s", resp.getBody()).isTrue();
    }

    private void backdateRefunds(long orderId, String utc) {
        updateLedger("UPDATE ledger_entries SET created_at = ? WHERE entry_type = 'REFUND_REVERSAL' AND order_id = ?",
                LocalDateTime.parse(utc), orderId);
    }

    private BigDecimal refundSum(String col, long orderId) {
        return jdbc.queryForObject("SELECT COALESCE(SUM(" + col + "),0) FROM ledger_entries "
                + "WHERE entry_type='REFUND_REVERSAL' AND order_id=?", BigDecimal.class, orderId);
    }

    @Test
    void refundInLaterMonthNetsInThatMonth() {
        long o = paidOrder(LocalDateTime.parse("2026-01-10T12:00"), acmeListing, 1);
        cancelThroughRealPath(o);
        backdateRefunds(o, "2026-02-03T12:00");

        BigDecimal rawRefund = refundSum("total_amount", o);
        BigDecimal rawGross = sumLedger("total_amount", o, acme.brand().getId());
        assertThat(rawRefund).as("real refund rows are stored negative").isLessThan(BigDecimal.ZERO);

        var rows = figures.salesByMonthAndBrand(JAN, FEB);
        MonthBrandFigures jan = row(rows, JAN, "Acme");
        MonthBrandFigures feb = row(rows, FEB, "Acme");
        assertThat(jan.refunds()).isEqualByComparingTo("0");
        assertThat(jan.grossSales()).isEqualByComparingTo(rawGross);
        assertThat(jan.sales()).isEqualByComparingTo(rawGross);
        assertThat(jan.commission()).isGreaterThan(BigDecimal.ZERO);
        assertThat(feb.grossSales()).isEqualByComparingTo("0");
        assertThat(feb.refunds()).isEqualByComparingTo(rawRefund);
        assertThat(feb.sales()).isEqualByComparingTo(feb.grossSales().add(feb.refunds()));
        assertThat(feb.commission()).isEqualByComparingTo(refundSum("commission_net", o));
        assertThat(feb.orders()).isZero();
    }

    @Test
    void refundsOfExcludedOrderNetInsideExcludedSales() {
        long o = paidOrder(LocalDateTime.parse("2026-01-10T12:00"), acmeListing, 1);
        cancelThroughRealPath(o);
        backdateRefunds(o, "2026-02-03T12:00");
        jdbc.update("INSERT INTO excluded_orders (order_id, reason, excluded_by, excluded_at) VALUES (?, 'test', 'a', now())", o);

        assertThat(figures.salesByMonthAndBrand(JAN, FEB)).isEmpty();
        var excluded = figures.excludedSalesByMonth(JAN, FEB);
        assertThat(excluded).hasSize(2);
        assertThat(excluded.get(0).month()).isEqualTo(JAN);
        assertThat(excluded.get(0).excludedSales()).isGreaterThan(BigDecimal.ZERO);
        assertThat(excluded.get(1).month()).isEqualTo(FEB);
        assertThat(excluded.get(1).excludedSales()).isEqualByComparingTo(excluded.get(0).excludedSales().negate());
    }

    @Test
    void berlinMonthEdge_winterBoundary() {
        paidOrder(LocalDateTime.parse("2025-12-31T22:59:59"), acmeListing, 1);
        paidOrder(LocalDateTime.parse("2025-12-31T23:00:00"), zetaListing, 1);
        var rows = figures.salesByMonthAndBrand(YearMonth.of(2025, 12), JAN);
        assertThat(row(rows, YearMonth.of(2025, 12), "Acme").orders()).isEqualTo(1);
        assertThat(row(rows, JAN, "Zeta").orders()).isEqualTo(1);
        assertThat(rows).hasSize(2);
    }

    @Test
    void berlinMonthEdge_dstBoundary() {
        paidOrder(LocalDateTime.parse("2026-03-31T21:59:59"), acmeListing, 1);
        paidOrder(LocalDateTime.parse("2026-03-31T22:00:00"), zetaListing, 1);
        var rows = figures.salesByMonthAndBrand(YearMonth.of(2026, 3), YearMonth.of(2026, 4));
        assertThat(row(rows, YearMonth.of(2026, 3), "Acme").orders()).isEqualTo(1);
        assertThat(row(rows, YearMonth.of(2026, 4), "Zeta").orders()).isEqualTo(1);
        assertThat(rows).hasSize(2);
    }

    @Test
    void excludedOrderLeavesSalesAndAppearsInExcludedSales() {
        long keep = paidOrder(LocalDateTime.parse("2026-01-10T12:00"), acmeListing, 1);
        long test = paidOrder(LocalDateTime.parse("2026-01-12T12:00"), acmeListing, 1);
        jdbc.update("INSERT INTO excluded_orders (order_id, reason, excluded_by, excluded_at) VALUES (?, 'test', 'a', now())", test);

        MonthBrandFigures acmeJan = row(figures.salesByMonthAndBrand(JAN, JAN), JAN, "Acme");
        assertThat(acmeJan.orders()).isEqualTo(1);
        assertThat(acmeJan.grossSales()).isEqualByComparingTo(sumLedger("total_amount", keep, acme.brand().getId()));

        var excluded = figures.excludedSalesByMonth(JAN, FEB);
        assertThat(excluded).hasSize(1);
        assertThat(excluded.get(0).month()).isEqualTo(JAN);
        assertThat(excluded.get(0).excludedSales()).isEqualByComparingTo(sumLedger("total_amount", test, acme.brand().getId()));
    }

    @Test
    void preV5RowWithNullCommission_countsZero() {
        long o = paidOrder(LocalDateTime.parse("2026-01-10T12:00"), acmeListing, 1);
        updateLedger("UPDATE ledger_entries SET commission_net = NULL WHERE order_id = ?", o);
        MonthBrandFigures r = row(figures.salesByMonthAndBrand(JAN, JAN), JAN, "Acme");
        assertThat(r.commission()).isEqualByComparingTo("0");
        assertThat(r.grossSales()).isGreaterThan(BigDecimal.ZERO);
    }

    @Test
    void firstLedgerMonth_nullWhenEmpty_thenEarliest() {
        assertThat(figures.firstLedgerMonth()).isNull();
        paidOrder(LocalDateTime.parse("2026-02-05T12:00"), acmeListing, 1);
        paidOrder(LocalDateTime.parse("2025-12-31T23:30"), zetaListing, 1);  // 1 Jan Berlin
        assertThat(figures.firstLedgerMonth()).isEqualTo(JAN);
    }
}
