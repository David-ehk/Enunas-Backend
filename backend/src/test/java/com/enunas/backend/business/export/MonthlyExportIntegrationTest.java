package com.enunas.backend.business.export;

import com.enunas.backend.business.AbstractBusinessIntegrationTest;
import com.enunas.backend.business.entry.EntryCategory;
import com.enunas.backend.business.entry.VatTreatment;
import com.enunas.backend.business.excluded.ExcludedOrderService;
import com.enunas.backend.business.recurring.RecurringCostService;
import com.enunas.backend.business.recurring.dto.RecurringCostRequest;
import com.enunas.backend.order.OrderRepository;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.HttpEntity;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import tools.jackson.databind.ObjectMapper;

import java.io.ByteArrayInputStream;
import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.time.LocalDateTime;
import java.time.YearMonth;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.zip.ZipEntry;
import java.util.zip.ZipInputStream;

import static org.assertj.core.api.Assertions.assertThat;

class MonthlyExportIntegrationTest extends AbstractBusinessIntegrationTest {

    private static final String BASE = "/admin/business";
    private final ObjectMapper objectMapper = new ObjectMapper();

    @Autowired RecurringCostService recurringCosts;
    @Autowired ExcludedOrderService excludedOrders;
    @Autowired OrderRepository orderRepository;

    private static Map<String, Object> body(String supplier, String amount, String type, String category) {
        Map<String, Object> m = new HashMap<>();
        m.put("type", type);
        m.put("category", category);
        m.put("supplier", supplier);
        m.put("description", "d");
        m.put("entryDate", "2026-05-10");
        m.put("amount", amount);
        m.put("vatTreatment", "NO_VAT");
        return m;
    }

    private long post(Map<String, Object> b) throws Exception {
        ResponseEntity<String> r = rest.exchange(BASE + "/entries", HttpMethod.POST, admin(b), String.class);
        assertThat(r.getStatusCode()).isEqualTo(HttpStatus.CREATED);
        return objectMapper.readTree(r.getBody()).get("id").asLong();
    }

    private Map<String, String> export(String month) throws Exception {
        ResponseEntity<byte[]> r = rest.exchange(BASE + "/export?month=" + month, HttpMethod.GET, admin(null),
                byte[].class);
        assertThat(r.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(r.getHeaders().getContentType().toString()).startsWith("application/zip");
        assertThat(r.getHeaders().getFirst("Content-Disposition")).contains("attachment")
                .contains("business-" + month + ".zip");
        Map<String, String> files = new LinkedHashMap<>();
        try (ZipInputStream zin = new ZipInputStream(new ByteArrayInputStream(r.getBody()), StandardCharsets.UTF_8)) {
            for (ZipEntry e = zin.getNextEntry(); e != null; e = zin.getNextEntry()) {
                files.put(e.getName(), new String(zin.readAllBytes(), StandardCharsets.UTF_8));
            }
        }
        return files;
    }

    @Test
    void zipContainsSixCsvFiles() throws Exception {
        assertThat(export("2026-05").keySet()).containsExactlyInAnyOrder("overview.csv", "overview-breakdown.csv",
                "entries.csv", "entry-history.csv", "recurring-costs.csv", "excluded-orders.csv");
    }

    @Test
    void entriesCsvIncludesVoidedEntry() throws Exception {
        long id = post(body("Vercel", "10.00", "COST", "SOFTWARE"));
        rest.exchange(BASE + "/entries/" + id + "/void", HttpMethod.POST, admin(Map.of("reason", "typo")),
                String.class);

        String entries = export("2026-05").get("entries.csv");
        assertThat(entries).contains("Vercel").contains("voided");
        assertThat(entries.lines().filter(l -> l.contains("Vercel")).findFirst().orElseThrow()).endsWith(",true");
    }

    @Test
    void historyCsvHasRowsForEditedEntry() throws Exception {
        long id = post(body("Vercel", "10.00", "COST", "SOFTWARE"));
        rest.exchange(BASE + "/entries/" + id, HttpMethod.PATCH, admin(body("Vercel", "12.00", "COST", "SOFTWARE")),
                String.class);

        String history = export("2026-05").get("entry-history.csv");
        assertThat(history).startsWith("entryId,changedAt,adminEmail,action,previousValues");
        assertThat(history).contains("," + "CREATE,").contains(",EDIT,").contains("admin@it.local");
    }

    @Test
    void textCellsAreFormulaEscaped() throws Exception {
        post(body("=HYPERLINK(\"x\")", "10.00", "COST", "SOFTWARE"));

        assertThat(export("2026-05").get("entries.csv")).contains("\"'=HYPERLINK(\"\"x\"\")\"");
    }

    @Test
    void negativeAmountStaysNumeric() throws Exception {
        post(body("Refund Co", "-5.00", "COST", "SOFTWARE"));

        String row = export("2026-05").get("entries.csv").lines().filter(l -> l.contains("Refund Co")).findFirst()
                .orElseThrow();
        assertThat(row).contains(",-5.00,").doesNotContain("'-5.00");
    }

    /** Parses CSV text (with quoted cells) into one map per row, keyed by header. */
    private static List<Map<String, String>> parse(String csv) {
        List<List<String>> rows = new ArrayList<>();
        List<String> row = new ArrayList<>();
        StringBuilder cur = new StringBuilder();
        boolean quoted = false;
        for (int i = 0; i < csv.length(); i++) {
            char c = csv.charAt(i);
            if (quoted) {
                if (c == '"' && i + 1 < csv.length() && csv.charAt(i + 1) == '"') { cur.append('"'); i++; }
                else if (c == '"') quoted = false;
                else cur.append(c);
            } else if (c == '"') quoted = true;
            else if (c == ',') { row.add(cur.toString()); cur.setLength(0); }
            else if (c == '\n') { row.add(cur.toString()); cur.setLength(0); rows.add(row); row = new ArrayList<>(); }
            else cur.append(c);
        }
        List<Map<String, String>> result = new ArrayList<>();
        for (List<String> r : rows.subList(1, rows.size())) {
            Map<String, String> m = new LinkedHashMap<>();
            for (int i = 0; i < rows.get(0).size(); i++) m.put(rows.get(0).get(i), r.get(i));
            result.add(m);
        }
        return result;
    }

    private long paidOrderInJan() {
        seedCustomer();
        var brand = seedBrand("Acme", "acme", "0.15");
        long listing = seedListing(brand.brand(), brand.user(), "100.00", 5);
        long id = orderId(postOrder(login("customer@it.local", "Customer123!"), null, List.of(item(listing, 1))));
        confirmPaid(id);
        backdateLedger(id, LocalDateTime.parse("2026-01-10T12:00"));
        return id;
    }

    private BigDecimal ledgerCommission(long orderId) {
        return jdbc.queryForObject("SELECT COALESCE(SUM(commission_net),0) FROM ledger_entries WHERE order_id=?",
                BigDecimal.class, orderId);
    }

    @Test
    void overviewCsvHasSalesCommissionAndLeftOver() throws Exception {
        long o = paidOrderInJan();
        Map<String, Object> cost = body("Hetzner", "30.00", "COST", "HOSTING");
        cost.put("entryDate", "2026-01-12");
        post(cost);

        List<Map<String, String>> rows = parse(export("2026-01").get("overview.csv"));
        assertThat(rows).hasSize(1);
        Map<String, String> r = rows.get(0);
        BigDecimal commission = ledgerCommission(o);
        assertThat(r.get("month")).isEqualTo("2026-01");
        assertThat(new BigDecimal(r.get("sales"))).isEqualByComparingTo("104.99");
        assertThat(new BigDecimal(r.get("commission"))).isEqualByComparingTo(commission);
        assertThat(new BigDecimal(r.get("allCosts"))).isEqualByComparingTo("30.00");
        assertThat(new BigDecimal(r.get("leftOver"))).isEqualByComparingTo(commission.subtract(new BigDecimal("30.00")));
        assertThat(r.get("orders")).isEqualTo("1");
    }

    @Test
    void overviewBreakdownHasCategoryAndBrandRows() throws Exception {
        long o = paidOrderInJan();
        Map<String, Object> cost = body("Hetzner", "30.00", "COST", "HOSTING");
        cost.put("entryDate", "2026-01-12");
        post(cost);

        List<Map<String, String>> rows = parse(export("2026-01").get("overview-breakdown.csv"));
        Map<String, String> cat = rows.stream().filter(r -> r.get("section").equals("CATEGORY")
                && r.get("name").equals("HOSTING")).findFirst().orElseThrow();
        assertThat(new BigDecimal(cat.get("amount"))).isEqualByComparingTo("30.00");
        Map<String, String> sup = rows.stream().filter(r -> r.get("section").equals("SUPPLIER")
                && r.get("name").equals("Hetzner")).findFirst().orElseThrow();
        assertThat(new BigDecimal(sup.get("amount"))).isEqualByComparingTo("30.00");
        Map<String, String> brand = rows.stream().filter(r -> r.get("section").equals("BRAND")).findFirst()
                .orElseThrow();
        assertThat(brand.get("name")).isEqualTo("Acme");
        assertThat(new BigDecimal(brand.get("sales"))).isEqualByComparingTo("104.99");
        assertThat(new BigDecimal(brand.get("commission"))).isEqualByComparingTo(ledgerCommission(o));
        assertThat(brand.get("orders")).isEqualTo("1");
        assertThat(brand.get("brandId")).isNotBlank();
    }

    @Test
    void recurringCostsCsvHasTemplatesWithQuotedSupplierAndEmptyLastMonth() throws Exception {
        recurringCosts.create(new RecurringCostRequest("Foo, \"Inc\"", EntryCategory.SOFTWARE,
                new BigDecimal("20.00"), VatTreatment.NO_VAT, null, null, null, "plan", YearMonth.of(2026, 1), null,
                null), "admin@it.local");

        String csv = export("2026-01").get("recurring-costs.csv");
        assertThat(csv).contains("\"Foo, \"\"Inc\"\"\"");
        Map<String, String> r = parse(csv).get(0);
        assertThat(r.get("supplier")).isEqualTo("Foo, \"Inc\"");
        assertThat(new BigDecimal(r.get("expectedAmount"))).isEqualByComparingTo("20.00");
        assertThat(r.get("firstMonth")).isEqualTo("2026-01");
        assertThat(r.get("lastMonth")).isEmpty();
        assertThat(r.get("active")).isEqualTo("true");
        // the open template also shows as an expected item in the month's breakdown
        assertThat(parse(export("2026-01").get("overview-breakdown.csv")))
                .anyMatch(b -> b.get("section").equals("EXPECTED") && b.get("name").equals("Foo, \"Inc\""));
    }

    @Test
    void excludedOrdersCsvHasOrderNumberReasonAndAdmin() throws Exception {
        long o = paidOrderInJan();
        excludedOrders.exclude(o, "test order", "admin@it.local");

        Map<String, String> r = parse(export("2026-01").get("excluded-orders.csv")).get(0);
        assertThat(r.get("orderId")).isEqualTo(String.valueOf(o));
        assertThat(r.get("orderNumber")).isEqualTo(orderRepository.findById(o).orElseThrow().getOrderNumber());
        assertThat(r.get("reason")).isEqualTo("test order");
        assertThat(r.get("excludedBy")).isEqualTo("admin@it.local");
    }

    @Test
    void badMonth_badRequest() {
        ResponseEntity<String> r = rest.exchange(BASE + "/export?month=nope", HttpMethod.GET, admin(null),
                String.class);
        assertThat(r.getStatusCode()).isEqualTo(HttpStatus.BAD_REQUEST);
    }

    @Test
    void customerGets403() {
        seedCustomer();
        HttpEntity<?> customer = new HttpEntity<>(null, auth(login("customer@it.local", "Customer123!")));
        ResponseEntity<String> r = rest.exchange(BASE + "/export?month=2026-05", HttpMethod.GET, customer,
                String.class);
        assertThat(r.getStatusCode()).isEqualTo(HttpStatus.FORBIDDEN);
    }
}
