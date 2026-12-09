package com.enunas.backend.order.integration;

import org.junit.jupiter.api.Test;
import org.springframework.http.HttpEntity;
import org.springframework.http.HttpMethod;
import org.springframework.http.ResponseEntity;

import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

@SuppressWarnings({"rawtypes", "unchecked"})
class ReturnShipmentIntegrationTest extends AbstractReturnRefundIntegrationTest {

    private static Map<String, Object> body(Object carrier, Object tracking, Object postage) {
        return Map.of("carrier", carrier, "trackingNumber", tracking, "postageCost", postage);
    }

    private static final Map<String, Object> VALID = body("DHL", "003404341234", 5.49);

    /** Fixture + a requested return on brand A's item. */
    private String requested(ReturnFixture f) {
        assertThat(requestReturn(f.customerToken(), f.orderId(), f.a2(), 1).getStatusCode().value()).isEqualTo(200);
        return returnNumberOf(f.orderId(), f.brandAId());
    }

    @Test
    void savesAndShowsInCustomerView() {
        ReturnFixture f = deliveredOrder(null);
        String rn = requested(f);
        jdbc.update("UPDATE returns SET reason = 'DAMAGED' WHERE return_number = ?", rn);

        ResponseEntity<Map> resp = saveShipment(f.customerToken(), f.orderId(), rn, VALID);

        assertThat(resp.getStatusCode().value()).isEqualTo(200);
        Map ret = ((List<Map>) resp.getBody().get("returns")).get(0);
        assertThat(ret.get("customerCarrier")).isEqualTo("DHL");
        assertThat(ret.get("customerTrackingNumber")).isEqualTo("003404341234");
        assertThat(((Number) ret.get("customerPostageCost")).doubleValue()).isEqualTo(5.49);
        assertThat(ret.get("customerShipmentAt")).isNotNull();
    }

    @Test
    void postageIgnoredForNonFaultyReason() {
        ReturnFixture f = deliveredOrder(null);
        String rn = requested(f);

        assertThat(saveShipment(f.customerToken(), f.orderId(), rn, VALID).getStatusCode().value()).isEqualTo(200);

        assertThat(returnRow(rn).get("customer_postage_cost")).isNull();
    }

    @Test
    void visibleToBrandAndAdmin() {
        ReturnFixture f = deliveredOrder(null);
        String rn = requested(f);
        assertThat(saveShipment(f.customerToken(), f.orderId(), rn, VALID).getStatusCode().value()).isEqualTo(200);

        ResponseEntity<Map> brand = rest.exchange("/brand/orders", HttpMethod.GET,
                new HttpEntity<>(auth(f.brandAToken())), Map.class);
        Map brandOrder = ((List<Map>) brand.getBody().get("content")).get(0);
        assertThat(((List<Map>) brandOrder.get("returns")).get(0).get("customerTrackingNumber"))
                .isEqualTo("003404341234");
        ResponseEntity<Map> admin = rest.exchange("/admin/orders/" + f.orderId(), HttpMethod.GET,
                new HttpEntity<>(auth(f.adminToken())), Map.class);
        assertThat(((List<Map>) admin.getBody().get("returns")).get(0).get("customerTrackingNumber"))
                .isEqualTo("003404341234");
    }

    @Test
    void validation400() {
        ReturnFixture f = deliveredOrder(null);
        String rn = requested(f);
        for (Map<String, Object> bad : List.of(
                body("", "T1", 5.49), body("DHL", "", 5.49), body("DHL", "x".repeat(65), 5.49),
                body("DHL", "T1", 0), body("DHL", "T1", 100.01), body("DHL", "T1", 5.499))) {
            assertThat(saveShipment(f.customerToken(), f.orderId(), rn, bad).getStatusCode().value())
                    .as(bad.toString()).isEqualTo(400);
        }
    }

    @Test
    void otherCustomersOrder404() {
        ReturnFixture f = deliveredOrder(null);
        String rn = requested(f);
        seedUser("other@it.local", "Other123!", com.enunas.backend.user.Role.CUSTOMER);
        String other = login("other@it.local", "Other123!");
        ResponseEntity<Map> asOther = saveShipment(other, f.orderId(), rn, VALID);
        assertThat(asOther.getStatusCode().value()).isEqualTo(404);
        assertThat(String.valueOf(asOther.getBody().get("message"))).contains("Order not found");
        ResponseEntity<Map> bogus = saveShipment(other, f.orderId(), "R-DOES-NOT-EXIST", VALID);
        assertThat(bogus.getStatusCode().value()).isEqualTo(404);
        assertThat(String.valueOf(bogus.getBody().get("message"))).contains("Order not found");

        long listing = jdbc.queryForObject("SELECT id FROM listings LIMIT 1", Long.class);
        ResponseEntity<Map> created = postOrder(f.customerToken(), null, List.of(item(listing, 1)));
        assertThat(created.getStatusCode().is2xxSuccessful()).isTrue();
        long second = orderId(created);
        assertThat(second).isNotEqualTo(f.orderId());
        ResponseEntity<Map> foreign = saveShipment(f.customerToken(), second, rn, VALID);
        assertThat(foreign.getStatusCode().value()).isEqualTo(404);
        assertThat(String.valueOf(foreign.getBody().get("message"))).contains("Return not found");

        Map<String, Object> row = returnRow(rn);
        assertThat(row.get("customer_carrier")).isNull();
        assertThat(row.get("customer_tracking_number")).isNull();
    }

    @Test
    void afterReceive409() {
        ReturnFixture f = deliveredOrder(null);
        String rn = receivedReturn(f, f.a2(), 1);
        assertThat(saveShipment(f.customerToken(), f.orderId(), rn, VALID).getStatusCode().value()).isEqualTo(409);
    }

    @Test
    void afterRelease409() {
        ReturnFixture f = deliveredOrder(null);
        String rn = receivedReturn(f, f.a2(), 1);
        assertThat(releaseRefund(f.adminToken(), rn, null).getStatusCode().value()).isEqualTo(200);
        assertThat(saveShipment(f.customerToken(), f.orderId(), rn, VALID).getStatusCode().value()).isEqualTo(409);
    }
}
