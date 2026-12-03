package com.enunas.backend.business.entry;

import com.enunas.backend.business.AbstractBusinessIntegrationTest;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.HttpEntity;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

class BusinessEntryControllerIntegrationTest extends AbstractBusinessIntegrationTest {

    private static final String BASE = "/admin/business";

    @Autowired ObjectMapper objectMapper;

    private static Map<String, Object> body(String category, String supplier, String desc, String date,
                                            String channel) {
        Map<String, Object> m = new java.util.HashMap<>();
        m.put("type", "COST");
        m.put("category", category);
        m.put("supplier", supplier);
        m.put("description", desc);
        m.put("entryDate", date);
        m.put("amount", "10.00");
        m.put("vatTreatment", "NO_VAT");
        if (channel != null) m.put("channel", channel);
        return m;
    }

    private ResponseEntity<String> post(Map<String, Object> b) {
        return rest.exchange(BASE + "/entries", HttpMethod.POST, admin(b), String.class);
    }

    private JsonNode get(String url) throws Exception {
        ResponseEntity<String> r = rest.exchange(BASE + url, HttpMethod.GET, admin(null), String.class);
        assertThat(r.getStatusCode()).isEqualTo(HttpStatus.OK);
        return objectMapper.readTree(r.getBody());
    }

    @Test
    void createThenList_returnsEntry() throws Exception {
        ResponseEntity<String> created = post(body("SOFTWARE", "Vercel", "plan", "2026-05-10", null));
        assertThat(created.getStatusCode()).isEqualTo(HttpStatus.CREATED);

        JsonNode list = get("/entries");
        assertThat(list).hasSize(1);
        assertThat(list.get(0).get("supplier").asText()).isEqualTo("Vercel");
    }

    @Test
    void overLengthSupplierOrHugeAmount_is400() {
        assertThat(post(body("SOFTWARE", "x".repeat(201), "d", "2026-05-10", null)).getStatusCode())
                .isEqualTo(HttpStatus.BAD_REQUEST);
        Map<String, Object> huge = body("SOFTWARE", "Vercel", "d", "2026-05-10", null);
        huge.put("amount", "10000000000");
        assertThat(post(huge).getStatusCode()).isEqualTo(HttpStatus.BAD_REQUEST);
        Map<String, Object> rc = Map.of("supplier", "x".repeat(201), "category", "SOFTWARE", "expectedAmount", "5",
                "vatTreatment", "NO_VAT", "firstMonth", "2026-05");
        assertThat(rest.exchange(BASE + "/recurring-costs", HttpMethod.POST, admin(rc), String.class).getStatusCode())
                .isEqualTo(HttpStatus.BAD_REQUEST);
    }

    @Test
    void listHidesVoidedUnlessRequested()throws Exception {
        long id = objectMapper.readTree(post(body("SOFTWARE", "Vercel", "x", "2026-05-10", null)).getBody())
                .get("id").asLong();
        ResponseEntity<String> v = rest.exchange(BASE + "/entries/" + id + "/void", HttpMethod.POST,
                admin(Map.of("reason", "typo")), String.class);
        assertThat(v.getStatusCode()).isEqualTo(HttpStatus.OK);

        assertThat(get("/entries")).isEmpty();
        assertThat(get("/entries?includeVoided=true")).hasSize(1);
    }

    @Test
    void filterByCategoryAndMonthRange() throws Exception {
        post(body("SOFTWARE", "A", "x", "2026-03-10", null));
        post(body("SOFTWARE", "B", "x", "2026-05-10", null));
        post(body("HOSTING", "C", "x", "2026-05-11", null));

        JsonNode r = get("/entries?category=SOFTWARE&from=2026-04&to=2026-06");
        assertThat(r).hasSize(1);
        assertThat(r.get(0).get("supplier").asText()).isEqualTo("B");
        // newest counting month first
        JsonNode all = get("/entries");
        assertThat(all.get(2).get("supplier").asText()).isEqualTo("A");
    }

    @Test
    void csvEscapesFormulaInDescription() {
        post(body("SOFTWARE", "Vercel", "=cmd|' /C calc'!A0", "2026-05-10", null));
        ResponseEntity<String> r = rest.exchange(BASE + "/entries.csv", HttpMethod.GET, admin(null), String.class);

        assertThat(r.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(r.getHeaders().getContentType().toString()).startsWith("text/csv");
        assertThat(r.getHeaders().getFirst("Content-Disposition")).contains("attachment").contains("entries.csv");
        assertThat(r.getBody()).contains("'=cmd|' /C calc'!A0");
        assertThat(r.getBody()).doesNotContain(",=cmd");
    }

    @Test
    void suppliersAreDistinctAndTrimmed() throws Exception {
        post(body("SOFTWARE", " Vercel", "x", "2026-05-10", null));
        post(body("HOSTING", "vercel", "y", "2026-05-11", null));
        post(body("HOSTING", "Acme", "y", "2026-05-12", null));

        JsonNode s = get("/suppliers");
        assertThat(s).hasSize(2);
        assertThat(s.get(0).asText()).isEqualTo("Acme");
    }

    @Test
    void customerGets403() {
        seedCustomer();
        ResponseEntity<String> r = rest.exchange(BASE + "/entries", HttpMethod.GET,
                new HttpEntity<>(auth(login("customer@it.local", "Customer123!"))), String.class);
        assertThat(r.getStatusCode()).isEqualTo(HttpStatus.FORBIDDEN);
    }

    @Test
    void unauthenticatedGets401or403() {
        ResponseEntity<String> r = rest.getForEntity(BASE + "/entries", String.class);
        assertThat(r.getStatusCode().value()).isIn(401, 403);
    }

    @Test
    void csvKeepsNegativeAmountUnprefixed() {
        Map<String, Object> b = body("SOFTWARE", "Vercel", "credit", "2026-05-10", null);
        b.put("amount", "-5.00");
        post(b);
        String csv = rest.exchange(BASE + "/entries.csv", HttpMethod.GET, admin(null), String.class).getBody();
        assertThat(csv).contains(",-5.00,").doesNotContain("'-5.00");
    }

    @Test
    void historyOfUnknownIdIs400() {
        ResponseEntity<String> r = rest.exchange(BASE + "/entries/999999/history", HttpMethod.GET, admin(null),
                String.class);
        assertThat(r.getStatusCode()).isEqualTo(HttpStatus.BAD_REQUEST);
    }

    @Test
    void malformedFromIs400() {
        ResponseEntity<String> r = rest.exchange(BASE + "/entries?from=2026-13", HttpMethod.GET, admin(null),
                String.class);
        assertThat(r.getStatusCode()).isEqualTo(HttpStatus.BAD_REQUEST);
    }
}
