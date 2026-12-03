package com.enunas.backend.business;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

import java.util.LinkedHashMap;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

/** Verifies the RAW JSON shape claimed by docs/frontend-handoff-business-dashboard.md. */
class JsonContractIntegrationTest extends AbstractBusinessIntegrationTest {

    private static final String BASE = "/admin/business";
    private static final String MONTH = "\\d{4}-\\d{2}";
    private static final String DATE = "\\d{4}-\\d{2}-\\d{2}";
    private static final String TS = "\\d{4}-\\d{2}-\\d{2}T\\d{2}:\\d{2}:\\d{2}(\\.\\d+)?";

    @Autowired ObjectMapper objectMapper;

    private JsonNode call(HttpMethod m, String url, Object body, HttpStatus expected) throws Exception {
        ResponseEntity<String> r = rest.exchange(BASE + url, m, admin(body), String.class);
        System.out.println("RAW " + m + " " + url + " -> " + r.getStatusCode() + " " + r.getBody());
        assertThat(r.getStatusCode()).isEqualTo(expected);
        return objectMapper.readTree(r.getBody());
    }

    private static void text(JsonNode n, String field, String regex) {
        JsonNode v = n.get(field);
        assertThat(v.isTextual()).as(field + " textual, was " + v).isTrue();
        assertThat(v.asText()).as(field).matches(regex);
    }

    private static void number(JsonNode n, String field) {
        JsonNode v = n.get(field);
        assertThat(v.isNumber()).as(field + " number, was " + v).isTrue();
    }

    @Test
    void entryJsonShape() throws Exception {
        Map<String, Object> b = new LinkedHashMap<>();
        b.put("type", "COST");
        b.put("category", "SOFTWARE");
        b.put("supplier", "Shopify");
        b.put("entryDate", "2026-05-10");
        b.put("countingMonth", "2026-05");
        b.put("amount", 119.00);
        b.put("vatTreatment", "GERMAN_VAT");
        b.put("vatRate", 19);
        JsonNode e = call(HttpMethod.POST, "/entries", b, HttpStatus.CREATED);

        text(e, "countingMonth", MONTH);
        text(e, "entryDate", DATE);
        number(e, "amount");
        number(e, "vatAmount");
        number(e, "countedAmount");
        text(e, "createdAt", TS);
        assertThat(e.get("voidedAt").isNull()).isTrue();

        JsonNode h = call(HttpMethod.GET, "/entries/" + e.get("id").asLong() + "/history", null, HttpStatus.OK);
        assertThat(h.isArray()).isTrue();
        text(h.get(0), "changedAt", TS);
    }

    @Test
    void overviewAndTotalsJsonShape() throws Exception {
        JsonNode o = call(HttpMethod.GET, "/overview?from=2026-05&to=2026-05", null, HttpStatus.OK);
        text(o, "from", MONTH);
        text(o, "to", MONTH);
        JsonNode m = o.get("months").get(0);
        text(m, "month", MONTH);
        number(m, "sales");
        number(m, "commission");
        assertThat(m.has("roasOnSales")).isTrue();
        assertThat(m.get("roasOnSales").isNull()).as("roasOnSales was " + m.get("roasOnSales")).isTrue();
        text(o.get("breakEven"), "month", MONTH);

        JsonNode t = call(HttpMethod.GET, "/totals", null, HttpStatus.OK);
        JsonNode start = t.get("start");
        assertThat(start == null || start.isNull() || (start.isTextual() && start.asText().matches(MONTH)))
                .as("start was " + start).isTrue();
        text(t, "through", MONTH);
    }

    @Test
    void recurringCostJsonShape() throws Exception {
        Map<String, Object> b = new LinkedHashMap<>();
        b.put("supplier", "Vercel");
        b.put("category", "SOFTWARE");
        b.put("expectedAmount", 20.00);
        b.put("vatTreatment", "REVERSE_CHARGE");
        b.put("vatRate", 19);
        b.put("firstMonth", "2026-05");
        b.put("active", true);
        JsonNode created = call(HttpMethod.POST, "/recurring-costs", b, HttpStatus.CREATED);
        text(created, "firstMonth", MONTH);
        number(created, "expectedAmount");

        JsonNode list = call(HttpMethod.GET, "/recurring-costs", null, HttpStatus.OK);
        text(list.get(0), "firstMonth", MONTH);
    }
}
