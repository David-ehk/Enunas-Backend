package com.enunas.backend.sizechart;

import com.enunas.backend.discount.integration.AbstractDiscountIntegrationTest;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.http.HttpEntity;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;

import java.util.HashMap;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

@SuppressWarnings({"rawtypes", "unchecked"})
class SizeChartIntegrationTest extends AbstractDiscountIntegrationTest {

    private static final String BASE = "/brandpartner/size-charts";

    private BrandFixture a;
    private String tokenA;
    private String tokenB;

    @BeforeEach
    void seed() {
        a = seedBrand("BrandA", "brand-a", "0.18");
        seedBrand("BrandB", "brand-b", "0.18");
        tokenA = login("brand-a@it.local", "Brand123!");
        tokenB = login("brand-b@it.local", "Brand123!");
    }

    static Map<String, Object> chart(String name, String gender, String kind, boolean isDefault) {
        Map<String, Object> body = new HashMap<>();
        body.put("name", name);
        body.put("gender", gender);
        body.put("kind", kind);
        body.put("isDefault", isDefault);
        body.put("rows", List.of(
                Map.of("size", "S", "position", 7, "chestMin", 90, "chestMax", 95, "waistMin", 76, "waistMax", 81),
                Map.of("size", "M", "position", 3, "chestMin", 96, "chestMax", 103, "waistMin", 82, "waistMax", 89)));
        return body;
    }

    private ResponseEntity<Map> call(HttpMethod method, String path, String token, Object body) {
        return rest.exchange(path, method, new HttpEntity<>(body, auth(token)), Map.class);
    }

    private long create(String token, Map<String, Object> body) {
        ResponseEntity<Map> res = call(HttpMethod.POST, BASE, token, body);
        assertThat(res.getStatusCode().is2xxSuccessful()).as("%s", res.getBody()).isTrue();
        return ((Number) res.getBody().get("id")).longValue();
    }

    private boolean isDefault(long id) {
        return jdbc.queryForObject("SELECT is_default FROM size_charts WHERE id = ?", Boolean.class, id);
    }

    @Test
    void create_returnsIsDefaultKey_serverPositions_andBodyMeasurementByDefault() {
        Map body = call(HttpMethod.POST, BASE, tokenA, chart("Tops", "MEN", "TOP", true)).getBody();

        assertThat(body).containsEntry("isDefault", true).doesNotContainKey("default")
                .containsEntry("measurementType", "BODY");
        assertThat(((Number) body.get("brandId")).longValue()).isEqualTo(a.brand().getId());
        List<Map> rows = (List<Map>) body.get("rows");
        assertThat(rows).extracting(r -> r.get("size")).containsExactly("S", "M");
        assertThat(rows).extracting(r -> r.get("position")).containsExactly(0, 1);
    }

    @Test
    void create_invalidRows_400_withReasons() {
        Map<String, Object> bad = chart("Tops", "MEN", "TOP", false);
        bad.put("rows", List.of(Map.of("size", "M", "chestMin", 100, "chestMax", 90)));

        ResponseEntity<Map> res = call(HttpMethod.POST, BASE, tokenA, bad);

        assertThat(res.getStatusCode()).isEqualTo(HttpStatus.BAD_REQUEST);
        assertThat((String) res.getBody().get("message")).contains("chest");
    }

    @Test
    void newDefault_clearsPreviousDefault_ofSameGenderAndKindOnly() {
        long first = create(tokenA, chart("First", "MEN", "TOP", true));
        long bottoms = create(tokenA, chart("Bottoms", "MEN", "BOTTOM", true));
        long second = create(tokenA, chart("Second", "MEN", "TOP", true));

        assertThat(isDefault(first)).isFalse();
        assertThat(isDefault(second)).isTrue();
        assertThat(isDefault(bottoms)).isTrue();
    }

    @Test
    void database_refusesTwoDefaultsForOneKey() {
        create(tokenA, chart("First", "MEN", "TOP", true));
        long second = create(tokenA, chart("Second", "MEN", "TOP", false));

        assertThatThrownBy(() -> jdbc.update("UPDATE size_charts SET is_default = true WHERE id = ?", second))
                .isInstanceOf(DataIntegrityViolationException.class);
    }

    @Test
    void put_replacesRows_evenWithTheSameSizeNames() {
        long id = create(tokenA, chart("Tops", "MEN", "TOP", true));

        ResponseEntity<Map> res = call(HttpMethod.PUT, BASE + "/" + id, tokenA, chart("Renamed", "MEN", "TOP", true));

        assertThat(res.getStatusCode()).as("%s", res.getBody()).isEqualTo(HttpStatus.OK);
        assertThat(res.getBody()).containsEntry("name", "Renamed").containsEntry("isDefault", true);
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM size_chart_rows", Integer.class)).isEqualTo(2);
    }

    @Test
    void otherBrandsChart_is404_andNotListed() {
        long id = create(tokenA, chart("Tops", "MEN", "TOP", false));

        assertThat(call(HttpMethod.GET, BASE + "/" + id, tokenB, null).getStatusCode()).isEqualTo(HttpStatus.NOT_FOUND);
        assertThat(call(HttpMethod.PUT, BASE + "/" + id, tokenB, chart("X", "MEN", "TOP", false)).getStatusCode())
                .isEqualTo(HttpStatus.NOT_FOUND);
        assertThat(call(HttpMethod.DELETE, BASE + "/" + id, tokenB, null).getStatusCode()).isEqualTo(HttpStatus.NOT_FOUND);
        assertThat(rest.exchange(BASE, HttpMethod.GET, new HttpEntity<>(auth(tokenB)), List.class).getBody()).isEmpty();
        assertThat(rest.exchange(BASE, HttpMethod.GET, new HttpEntity<>(auth(tokenA)), List.class).getBody()).hasSize(1);
    }

    @Test
    void delete_204_whenUnused_409_withCount_whenUsed() {
        long unused = create(tokenA, chart("Unused", "MEN", "TOP", false));
        long used = create(tokenA, chart("Used", "WOMEN", "TOP", false));
        seedListing(a.brand(), a.user(), "119.00", 1);
        jdbc.update("UPDATE products SET size_chart_id = ?, status = 'ARCHIVED'", used);

        assertThat(call(HttpMethod.DELETE, BASE + "/" + unused, tokenA, null).getStatusCode())
                .isEqualTo(HttpStatus.NO_CONTENT);
        ResponseEntity<Map> res = call(HttpMethod.DELETE, BASE + "/" + used, tokenA, null);
        assertThat(res.getStatusCode()).isEqualTo(HttpStatus.CONFLICT);
        assertThat(res.getBody()).containsEntry("code", "SIZE_CHART_IN_USE");
        assertThat((String) res.getBody().get("message")).contains("1 product");
    }

    @Test
    void onlyBrandPartners_mayUseBrandEndpoints() {
        seedAdmin();
        seedCustomer();

        assertThat(call(HttpMethod.POST, BASE, login("admin@it.local", "Admin123!"), chart("X", "MEN", "TOP", false))
                .getStatusCode()).isEqualTo(HttpStatus.FORBIDDEN);
        assertThat(call(HttpMethod.POST, BASE, login("customer@it.local", "Customer123!"), chart("X", "MEN", "TOP", false))
                .getStatusCode()).isEqualTo(HttpStatus.FORBIDDEN);
        assertThat(rest.getForEntity(BASE, String.class).getStatusCode()).isEqualTo(HttpStatus.UNAUTHORIZED);
    }

    @Test
    void adminList_filtersByBrand() {
        create(tokenA, chart("A", "MEN", "TOP", false));
        create(tokenB, chart("B", "MEN", "TOP", false));
        seedAdmin();
        String admin = login("admin@it.local", "Admin123!");

        Map filtered = call(HttpMethod.GET, "/admin/size-charts?brandId=" + a.brand().getId(), admin, null).getBody();
        Map all = call(HttpMethod.GET, "/admin/size-charts", admin, null).getBody();

        assertThat((List<Map>) filtered.get("content")).extracting(c -> c.get("name")).containsExactly("A");
        assertThat((List<Map>) all.get("content")).hasSize(2);
    }
}
