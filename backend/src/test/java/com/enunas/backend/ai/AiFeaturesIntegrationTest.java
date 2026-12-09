package com.enunas.backend.ai;

import com.enunas.backend.discount.integration.AbstractDiscountIntegrationTest;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.core.io.ByteArrayResource;
import org.springframework.http.HttpEntity;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.util.LinkedMultiValueMap;
import org.springframework.util.MultiValueMap;

import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

@SuppressWarnings({"rawtypes", "unchecked"})
class AiFeaturesIntegrationTest extends AbstractDiscountIntegrationTest {

    static final FakeOpenAi OPENAI = new FakeOpenAi();

    @DynamicPropertySource
    static void openAi(DynamicPropertyRegistry registry) {
        registry.add("app.openai.base-url", OPENAI::baseUrl);
        registry.add("app.openai.api-key", () -> "sk-test-secret");
        registry.add("app.openai.timeout", () -> "2s");
        registry.add("app.openai.suggest-timeout", () -> "2s");
        registry.add("app.openai.daily-suggestion-limit", () -> "3");
    }

    private static final String EXTRACT = "/brandpartner/size-charts/extract";
    private static final String SUGGEST = "/brandpartner/product-suggestions";
    private static final byte[] PNG = {(byte) 0x89, 'P', 'N', 'G', 13, 10, 26, 10, 0, 0};

    private String token;

    @BeforeEach
    void seed() {
        OPENAI.reset();
        seedBrand("BrandA", "brand-a", "0.18");
        seedBrand("BrandB", "brand-b", "0.18");
        token = login("brand-a@it.local", "Brand123!");
    }

    private static String draft(String rows) {
        return """
                {"name":"Tops","gender":null,"kind":null,"measurementType":"GARMENT","rows":%s,
                 "warnings":["Converted from inches","Garment measurements detected"],"confidence":"medium"}
                """.formatted(rows);
    }

    private static String row(String size, String chestMin) {
        return """
                {"size":"%s","chestMin":%s,"chestMax":null,"waistMin":null,"waistMax":null,"hipsMin":null,
                 "hipsMax":null,"shoulders":null,"sleeve":null,"inseam":null}
                """.formatted(size, chestMin);
    }

    private ResponseEntity<Map> json(String path, String bearer, Object body) {
        return rest.exchange(path, HttpMethod.POST, new HttpEntity<>(body, auth(bearer)), Map.class);
    }

    private ResponseEntity<Map> upload(byte[] bytes, String filename, MediaType type, String text) {
        MultiValueMap<String, Object> parts = new LinkedMultiValueMap<>();
        if (bytes != null) {
            HttpHeaders partHeaders = new HttpHeaders();
            partHeaders.setContentType(type);
            parts.add("file", new HttpEntity<>(new ByteArrayResource(bytes) {
                @Override
                public String getFilename() {
                    return filename;
                }
            }, partHeaders));
        }
        if (text != null) parts.add("text", text);
        HttpHeaders headers = new HttpHeaders();
        headers.setBearerAuth(token);
        headers.setContentType(MediaType.MULTIPART_FORM_DATA);
        return rest.exchange(EXTRACT, HttpMethod.POST, new HttpEntity<>(parts, headers), Map.class);
    }

    private int uses() {
        return jdbc.queryForObject("SELECT COALESCE(SUM(uses), 0) FROM ai_usage", Integer.class);
    }

    // ===== size chart extraction =====

    @Test
    void text_returnsDraft_roundedToHalfCm_andSavesNothing() {
        OPENAI.answer(draft("[" + row("M", "96.3") + "]"));

        ResponseEntity<Map> res = json(EXTRACT, token, Map.of("text", "Size M chest 37.9in"));

        assertThat(res.getStatusCode()).as("%s", res.getBody()).isEqualTo(HttpStatus.OK);
        assertThat(res.getBody()).containsEntry("measurementType", "GARMENT").containsEntry("gender", null)
                .containsEntry("confidence", "medium");
        assertThat((List<String>) res.getBody().get("warnings")).contains("Converted from inches");
        Map first = (Map) ((List) res.getBody().get("rows")).get(0);
        assertThat(first.get("chestMin").toString()).isEqualTo("96.5");
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM size_charts", Integer.class)).isZero();
        assertThat(res.getBody().toString()).doesNotContain("sk-test-secret");
    }

    @Test
    void request_carriesKey_strictSchema_andThePromptRules() {
        OPENAI.answer(draft("[" + row("M", "96") + "]"));

        json(EXTRACT, token, Map.of("text", "x"));

        assertThat(OPENAI.authHeaders).containsExactly("Bearer sk-test-secret");
        assertThat(OPENAI.requests.getFirst()).contains("json_schema", "\"strict\":true", "2.54", "0.5",
                "pit to pit", "half chest", "flat width", "GARMENT", "never invent", "\"store\":false");
    }

    @Test
    void png_isSentAsImage_pdf_asFile() {
        OPENAI.answer(draft("[" + row("M", "96") + "]"));

        assertThat(upload(PNG, "g.png", MediaType.IMAGE_PNG, null).getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(upload("%PDF-1.7 x".getBytes(), "g.pdf", MediaType.APPLICATION_PDF, null).getStatusCode())
                .isEqualTo(HttpStatus.OK);

        assertThat(OPENAI.requests.get(0)).contains("input_image", "data:image/png;base64,");
        assertThat(OPENAI.requests.get(1)).contains("input_file", "data:application/pdf;base64,");
    }

    @Test
    void badInput_400_withoutCallingOpenAi_orSpendingQuota() {
        byte[] tooBig = new byte[10 * 1024 * 1024 + 1];
        System.arraycopy(PNG, 0, tooBig, 0, PNG.length);

        assertThat(upload("hello".getBytes(), "g.png", MediaType.IMAGE_PNG, null).getStatusCode()).isEqualTo(HttpStatus.BAD_REQUEST);
        assertThat(upload("GIF89a..".getBytes(), "g.gif", MediaType.IMAGE_GIF, null).getStatusCode()).isEqualTo(HttpStatus.BAD_REQUEST);
        assertThat(upload(tooBig, "g.png", MediaType.IMAGE_PNG, null).getStatusCode()).isEqualTo(HttpStatus.BAD_REQUEST);
        assertThat(upload(PNG, "g.png", MediaType.IMAGE_PNG, "and text").getStatusCode()).isEqualTo(HttpStatus.BAD_REQUEST);
        assertThat(upload(null, null, null, " ").getStatusCode()).isEqualTo(HttpStatus.BAD_REQUEST);
        assertThat(json(EXTRACT, token, Map.of("text", "x".repeat(20_001))).getStatusCode()).isEqualTo(HttpStatus.BAD_REQUEST);
        assertThat(OPENAI.requests).isEmpty();
        assertThat(uses()).isZero();
    }

    @Test
    void invalidModelOutput_422_withReasons() {
        for (String rows : List.of("[" + row("M", "960") + "]", "[]", "[" + row("M", "96") + "," + row("M", "97") + "]")) {
            OPENAI.answer(draft(rows));
            ResponseEntity<Map> res = json(EXTRACT, token, Map.of("text", "x"));
            assertThat(res.getStatusCode()).as(rows).isEqualTo(HttpStatus.UNPROCESSABLE_CONTENT);
            assertThat(res.getBody()).containsEntry("code", "SIZE_CHART_DRAFT_INVALID");
        }
    }

    @Test
    void twentyFirstExtractionOfTheDay_429_perBrand() {
        OPENAI.answer(draft("[" + row("M", "96") + "]"));
        for (int i = 0; i < 20; i++) {
            assertThat(json(EXTRACT, token, Map.of("text", "x")).getStatusCode()).isEqualTo(HttpStatus.OK);
        }

        ResponseEntity<Map> res = json(EXTRACT, token, Map.of("text", "x"));

        assertThat(res.getStatusCode()).isEqualTo(HttpStatus.TOO_MANY_REQUESTS);
        assertThat(res.getBody()).containsEntry("code", "AI_DAILY_LIMIT");
        assertThat(OPENAI.requests).hasSize(20);
        assertThat(json(EXTRACT, login("brand-b@it.local", "Brand123!"), Map.of("text", "x")).getStatusCode())
                .isEqualTo(HttpStatus.OK);
    }

    @Test
    void slowProvider_504_failingProvider_502() {
        OPENAI.delay(4000);
        assertThat(json(EXTRACT, token, Map.of("text", "x")).getStatusCode()).isEqualTo(HttpStatus.GATEWAY_TIMEOUT);

        OPENAI.reset();
        OPENAI.fail(500);
        assertThat(json(EXTRACT, token, Map.of("text", "x")).getStatusCode()).isEqualTo(HttpStatus.BAD_GATEWAY);
        assertThat(OPENAI.requests).as("no silent retries").hasSize(1);

        OPENAI.reset();
        OPENAI.answer("not json");
        assertThat(json(EXTRACT, token, Map.of("text", "x")).getStatusCode()).isEqualTo(HttpStatus.BAD_GATEWAY);
    }

    @Test
    void onlyBrandPartners() {
        seedCustomer();
        String customer = login("customer@it.local", "Customer123!");

        assertThat(json(EXTRACT, customer, Map.of("text", "x")).getStatusCode()).isEqualTo(HttpStatus.FORBIDDEN);
        assertThat(json(SUGGEST, customer, Map.of("query", "hoodie")).getStatusCode()).isEqualTo(HttpStatus.FORBIDDEN);
    }

    // ===== product name / description suggestions =====

    @Test
    void suggestions_areCappedAtThree_andHtmlIsDropped() {
        OPENAI.answer("""
                {"suggestions":[{"name":"<b>x</b>","description":"d"},{"name":"One","description":"d1"},
                {"name":"Two","description":"d2"},{"name":"Three","description":"d3"},{"name":"Four","description":"d4"}]}
                """);

        ResponseEntity<Map> res = json(SUGGEST, token,
                Map.of("query", "black oversized hoodie", "gender", "MEN", "category", "CLOTHING"));

        assertThat(res.getStatusCode()).as("%s", res.getBody()).isEqualTo(HttpStatus.OK);
        assertThat((List<Map>) res.getBody().get("suggestions")).extracting(s -> s.get("name"))
                .containsExactly("One", "Two", "Three");
        assertThat(OPENAI.requests.getFirst()).contains("black oversized hoodie", "German", "MEN", "CLOTHING");
    }

    @Test
    void suggestions_validateInput_andHaveTheirOwnDailyLimit() {
        assertThat(json(SUGGEST, token, Map.of("query", "ho")).getStatusCode()).isEqualTo(HttpStatus.BAD_REQUEST);
        assertThat(json(SUGGEST, token, Map.of("query", "hoodie", "language", "fr")).getStatusCode())
                .isEqualTo(HttpStatus.BAD_REQUEST);
        OPENAI.answer("{\"suggestions\":[]}");
        for (int i = 0; i < 3; i++) {
            assertThat(json(SUGGEST, token, Map.of("query", "hoodie")).getStatusCode()).isEqualTo(HttpStatus.OK);
        }

        assertThat(json(SUGGEST, token, Map.of("query", "hoodie")).getStatusCode()).isEqualTo(HttpStatus.TOO_MANY_REQUESTS);
    }
}
