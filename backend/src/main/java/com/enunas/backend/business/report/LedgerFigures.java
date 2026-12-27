package com.enunas.backend.business.report;

import com.enunas.backend.business.shared.BerlinMonths;
import lombok.RequiredArgsConstructor;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;

import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.time.YearMonth;
import java.time.ZoneOffset;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;

/**
 * Read-only SQL over ledger_entries, bucketed by Berlin month. Never writes.
 * Commission deliberately excludes excluded orders, so it differs from SettlementService for months with exclusions.
 */
@Component
@RequiredArgsConstructor
public class LedgerFigures {

    private static final String TYPES = "'ORDER_PAYMENT','SHIPPING_REVENUE','REFUND_REVERSAL'";
    private static final String BERLIN_MONTH_OF =
            "to_char((%s AT TIME ZONE 'UTC') AT TIME ZONE 'Europe/Berlin', 'YYYY-MM')";
    private static final String MONTH = BERLIN_MONTH_OF.formatted("l.created_at");
    private static final String IN_RANGE =
            " l.entry_type IN (" + TYPES + ") AND l.created_at >= :start AND l.created_at < :end ";
    private static final String NOT_EXCLUDED =
            "NOT EXISTS (SELECT 1 FROM excluded_orders x WHERE x.order_id = l.order_id) ";
    /** Refunds and late corrections can still land this long after the return window closes. */
    private static final int SETTLEMENT_GRACE_DAYS = 14;

    public record MonthCustomers(YearMonth month, long orderingCustomers, long newCustomers) {}

    private final JdbcClient jdbc;

    public List<MonthBrandFigures> salesByMonthAndBrand(YearMonth from, YearMonth to) {
        return jdbc.sql("SELECT " + MONTH + " AS month, l.brand_partner_id AS brand_id, b.brand_name, "
                        + "COALESCE(SUM(l.total_amount) FILTER (WHERE l.entry_type <> 'REFUND_REVERSAL'), 0) AS gross, "
                        + "COALESCE(SUM(l.total_amount) FILTER (WHERE l.entry_type = 'REFUND_REVERSAL'), 0) AS refunds, "
                        + "COALESCE(SUM(l.commission_net), 0) AS commission, "
                        + "COUNT(DISTINCT CASE WHEN l.entry_type = 'ORDER_PAYMENT' THEN l.order_id END) AS orders "
                        + "FROM ledger_entries l JOIN brand_partners b ON b.id = l.brand_partner_id "
                        + "WHERE" + IN_RANGE
                        + "AND " + NOT_EXCLUDED
                        + "GROUP BY 1, 2, 3 ORDER BY 1, 3")
                .param("start", BerlinMonths.startUtc(from)).param("end", BerlinMonths.endUtc(to))
                .query((rs, i) -> new MonthBrandFigures(YearMonth.parse(rs.getString("month")), rs.getLong("brand_id"),
                        rs.getString("brand_name"), rs.getBigDecimal("gross"), rs.getBigDecimal("refunds"),
                        rs.getBigDecimal("gross").add(rs.getBigDecimal("refunds")), rs.getBigDecimal("commission"),
                        rs.getLong("orders")))
                .list();
    }

    /** Distinct paid orders per Berlin month (an order spanning several brands counts once). */
    public Map<YearMonth, Long> ordersByMonth(YearMonth from, YearMonth to) {
        Map<YearMonth, Long> result = new HashMap<>();
        jdbc.sql("SELECT " + MONTH + " AS month, COUNT(DISTINCT l.order_id) AS orders FROM ledger_entries l WHERE"
                        + IN_RANGE + "AND l.entry_type = 'ORDER_PAYMENT' "
                        + "AND " + NOT_EXCLUDED + "GROUP BY 1")
                .param("start", BerlinMonths.startUtc(from)).param("end", BerlinMonths.endUtc(to))
                .query((rs, i) -> result.put(YearMonth.parse(rs.getString("month")), rs.getLong("orders")))
                .list();
        return result;
    }

    public List<MonthExcluded> excludedSalesByMonth(YearMonth from, YearMonth to) {
        return jdbc.sql("SELECT " + MONTH + " AS month, SUM(l.total_amount) AS excluded "
                        + "FROM ledger_entries l WHERE" + IN_RANGE
                        + "AND EXISTS (SELECT 1 FROM excluded_orders x WHERE x.order_id = l.order_id) GROUP BY 1 ORDER BY 1")
                .param("start", BerlinMonths.startUtc(from)).param("end", BerlinMonths.endUtc(to))
                .query((rs, i) -> new MonthExcluded(YearMonth.parse(rs.getString("month")), rs.getBigDecimal("excluded")))
                .list();
    }

    /** Berlin month of the earliest sales/refund ledger row; null when there is none. */
    public YearMonth firstLedgerMonth() {
        return jdbc.sql("SELECT to_char((MIN(created_at) AT TIME ZONE 'UTC') AT TIME ZONE 'Europe/Berlin', 'YYYY-MM') "
                        + "FROM ledger_entries l WHERE l.entry_type IN (" + TYPES + ") AND " + NOT_EXCLUDED)
                .query(String.class).optional().map(BerlinMonths::parse).orElse(null);
    }

    /** Buyers of non-excluded paid orders; "new" = month of the buyer's earliest such row over all time. */
    public List<MonthCustomers> customersByMonth(YearMonth from, YearMonth to) {
        String cur = BERLIN_MONTH_OF.formatted("p.c");
        String first = BERLIN_MONTH_OF.formatted("p.first_c");
        return jdbc.sql("SELECT " + cur + " AS month, COUNT(DISTINCT p.b) AS ordering, "
                        + "COUNT(DISTINCT p.b) FILTER (WHERE " + cur + " = " + first + ") AS fresh FROM ("
                        + "SELECT o.buyer_id AS b, l.created_at AS c, MIN(l.created_at) OVER (PARTITION BY o.buyer_id) AS first_c "
                        + "FROM ledger_entries l JOIN orders o ON o.id = l.order_id "
                        + "WHERE l.entry_type = 'ORDER_PAYMENT' AND " + NOT_EXCLUDED + ") p "
                        + "WHERE p.c >= :start AND p.c < :end GROUP BY 1 ORDER BY 1")
                .param("start", BerlinMonths.startUtc(from)).param("end", BerlinMonths.endUtc(to))
                .query((rs, i) -> new MonthCustomers(YearMonth.parse(rs.getString("month")), rs.getLong("ordering"),
                        rs.getLong("fresh")))
                .list();
    }

    /** Distinct buyers of non-excluded paid orders over all time; every such buyer is new once, so both counts match. */
    public MonthCustomers customersOverall() {
        long n = jdbc.sql("SELECT COUNT(DISTINCT o.buyer_id) FROM ledger_entries l JOIN orders o ON o.id = l.order_id "
                        + "WHERE l.entry_type = 'ORDER_PAYMENT' AND " + NOT_EXCLUDED)
                .query(Long.class).single();
        return new MonthCustomers(null, n, n);
    }

    /** Pre-V5 rows have no commission_net; their platform_fee is reported separately, never in left over. */
    public BigDecimal legacyCommissionGross() {
        return jdbc.sql("SELECT COALESCE(SUM(l.platform_fee), 0) FROM ledger_entries l "
                        + "WHERE l.entry_type IN ('ORDER_PAYMENT','REFUND_REVERSAL') AND l.commission_net IS NULL AND "
                        + NOT_EXCLUDED)
                .query(BigDecimal.class).single();
    }

    /** Platform-funded discount per Berlin month of the order's first ORDER_PAYMENT row (null amounts count 0). */
    public Map<YearMonth, BigDecimal> platformDiscountsByMonth(YearMonth from, YearMonth to) {
        Map<YearMonth, BigDecimal> result = new HashMap<>();
        jdbc.sql("SELECT " + BERLIN_MONTH_OF.formatted("f.c") + " AS month, "
                        + "SUM(COALESCE(o.platform_discount_amount, 0)) AS amount "
                        + "FROM (SELECT l.order_id, MIN(l.created_at) AS c FROM ledger_entries l "
                        + "WHERE l.entry_type = 'ORDER_PAYMENT' AND " + NOT_EXCLUDED + "GROUP BY l.order_id) f "
                        + "JOIN orders o ON o.id = f.order_id WHERE f.c >= :start AND f.c < :end GROUP BY 1")
                .param("start", BerlinMonths.startUtc(from)).param("end", BerlinMonths.endUtc(to))
                .query((rs, i) -> result.put(YearMonth.parse(rs.getString("month")), rs.getBigDecimal("amount")))
                .list();
        return result;
    }

    public record MonthUpsell(YearMonth month, long orders, BigDecimal cost) {
        static final MonthUpsell NONE = new MonthUpsell(null, 0, BigDecimal.ZERO);
    }

    /**
     * Orders bought with an upsell offer and the net commission Enunas gave up for them, per Berlin month
     * of payment. An order whose offer item was cancelled or refunded is left out: that discount cost nothing.
     */
    public Map<YearMonth, MonthUpsell> upsellByMonth(YearMonth from, YearMonth to) {
        return jdbc.sql("SELECT " + BERLIN_MONTH_OF.formatted("f.c") + " AS month, COUNT(DISTINCT o.id) AS orders, "
                        + "SUM(i.platform_discount_share) AS cost "
                        + "FROM (SELECT l.order_id, MIN(l.created_at) AS c FROM ledger_entries l "
                        + "WHERE l.entry_type = 'ORDER_PAYMENT' AND " + NOT_EXCLUDED + "GROUP BY l.order_id) f "
                        + "JOIN orders o ON o.id = f.order_id JOIN order_items i ON i.order_id = o.id "
                        + "WHERE f.c >= :start AND f.c < :end AND o.upsell_offer_id IS NOT NULL "
                        + "AND o.status NOT IN ('CANCELLED','REFUNDED') AND i.cancelled_at IS NULL "
                        + "AND i.platform_discount_share > 0 AND NOT EXISTS (SELECT 1 FROM return_items ri "
                        + "JOIN returns r ON r.id = ri.return_order_id "
                        + "WHERE ri.order_item_id = i.id AND r.status = 'REFUNDED') GROUP BY 1")
                .param("start", BerlinMonths.startUtc(from)).param("end", BerlinMonths.endUtc(to))
                .query((rs, i) -> new MonthUpsell(YearMonth.parse(rs.getString("month")), rs.getLong("orders"),
                        rs.getBigDecimal("cost")))
                .list().stream().collect(Collectors.toMap(MonthUpsell::month, u -> u));
    }

    /** Months still inside return window + 14 days, or with an order that has an open return/refund. */
    public Set<YearMonth> monthsThatCanStillChange(YearMonth from, YearMonth to, int returnPeriodDays) {
        Set<YearMonth> result = new HashSet<>();
        LocalDateTime now = LocalDateTime.now(ZoneOffset.UTC);
        for (YearMonth m : BerlinMonths.range(from, to)) {
            if (now.isBefore(BerlinMonths.endUtc(m).plusDays(returnPeriodDays + (long) SETTLEMENT_GRACE_DAYS))) result.add(m);
        }
        jdbc.sql("SELECT DISTINCT " + MONTH + " AS month FROM ledger_entries l JOIN returns r ON r.order_id = l.order_id "
                        + "WHERE l.entry_type = 'ORDER_PAYMENT' AND l.created_at >= :start AND l.created_at < :end "
                        + "AND " + NOT_EXCLUDED
                        + "AND (r.status IN ('REQUESTED','APPROVED','RECEIVED') OR r.refund_state = 'PENDING')")
                .param("start", BerlinMonths.startUtc(from)).param("end", BerlinMonths.endUtc(to))
                .query((rs, i) -> result.add(YearMonth.parse(rs.getString("month")))).list();
        return result;
    }
}
