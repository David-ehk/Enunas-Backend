package com.enunas.backend.order.integration;

import org.junit.jupiter.api.Test;
import org.springframework.http.HttpEntity;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpMethod;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.test.context.TestPropertySource;

import java.time.LocalDate;
import java.time.ZoneId;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

// Fixtures log in and order several times per test from one IP; keep those limits out of the way.
@TestPropertySource(properties = {"app.rate-limit.enabled=true", "app.rate-limit.rules.login.limit=1000",
        "app.rate-limit.rules.checkout.limit=1000"})
@SuppressWarnings({"rawtypes", "unchecked"})
class WithdrawalLookupIntegrationTest extends AbstractReturnRefundIntegrationTest {

    private ResponseEntity<Map> lookup(String ip, String orderNumber, String email) {
        HttpHeaders h = new HttpHeaders();
        h.set("X-Forwarded-For", ip);
        h.setContentType(MediaType.APPLICATION_JSON);
        return rest.exchange("/public/withdrawals/lookup", HttpMethod.POST,
                new HttpEntity<>(Map.of("orderNumber", orderNumber, "email", email), h), Map.class);
    }

    private String numberOf(long orderId) {
        return jdbc.queryForObject("SELECT order_number FROM orders WHERE id = ?", String.class, orderId);
    }

    private Map item(ResponseEntity<Map> r, long itemId) {
        return ((List<Map>) r.getBody().get("items")).stream()
                .filter(i -> ((Number) i.get("itemId")).longValue() == itemId).findFirst().orElseThrow();
    }

    @Test
    void unknownOrderAndWrongEmail_giveIdentical404() {
        Fixture f = paidTwoBrandOrder(null);
        ResponseEntity<Map> unknown = lookup("198.51.100.1", "NOPE-1", "customer@it.local");
        ResponseEntity<Map> wrong = lookup("198.51.100.1", numberOf(f.orderId()), "other@it.local");

        assertThat(unknown.getStatusCode().value()).isEqualTo(404);
        assertThat(wrong.getStatusCode().value()).isEqualTo(404);
        assertThat(wrong.getBody().get("message")).isEqualTo(unknown.getBody().get("message"));
        assertThat(wrong.getBody().get("error")).isEqualTo(unknown.getBody().get("error"));
    }

    @Test
    void unpaidOrder_is409WithGermanText() {
        Fixture f = unpaidTwoBrandOrder(null);
        ResponseEntity<Map> r = lookup("198.51.100.2", numberOf(f.orderId()), "Customer@IT.local");

        assertThat(r.getStatusCode().value()).isEqualTo(409);
        assertThat(r.getBody().get("message")).isEqualTo("Diese Bestellung ist noch nicht bezahlt.");
    }

    @Test
    void paidUnshipped_itemNotShippedButWithdrawable() {
        Fixture f = paidTwoBrandOrder(null);
        ResponseEntity<Map> r = lookup("198.51.100.3", numberOf(f.orderId()), "customer@it.local");

        assertThat(r.getStatusCode().value()).isEqualTo(200);
        Map a1 = item(r, f.a1());
        assertThat(a1.get("status")).isEqualTo("NOT_SHIPPED");
        assertThat(a1.get("withdrawable")).isEqualTo(true);
        assertThat(a1.get("reasonNotWithdrawable")).isNull();
        assertThat(a1.get("deadline")).isNull();
        assertThat(a1.get("productName")).isNotNull();
        assertThat(a1.get("brandName")).isEqualTo("BrandA");
    }

    @Test
    void lookup_returnsTheNameOfTheOrder() {
        Fixture f = paidTwoBrandOrder(null);
        ResponseEntity<Map> r = lookup("198.51.100.9", numberOf(f.orderId()), "customer@it.local");

        assertThat(r.getBody().get("customerName")).isEqualTo("John Doe");
    }

    @Test
    void deliveredThirtyDaysAgo_deadlinePassed() {
        ReturnFixture f = deliveredOrder(null);
        jdbc.update("UPDATE orders SET delivered_at = now() - interval '30 days' WHERE id = ?", f.orderId());
        ResponseEntity<Map> r = lookup("198.51.100.4", numberOf(f.orderId()), "customer@it.local");

        Map a1 = item(r, f.a1());
        assertThat(a1.get("status")).isEqualTo("DELIVERED");
        assertThat(a1.get("withdrawable")).isEqualTo(false);
        assertThat(a1.get("reasonNotWithdrawable")).isEqualTo("DEADLINE_PASSED");
        assertThat(a1.get("deadline")).isNotNull();
    }

    @Test
    void onDay14_stillWithdrawable_whateverTheTimeOfDelivery() {
        ReturnFixture f = deliveredOrder(null);
        ZoneId berlin = ZoneId.of("Europe/Berlin");
        jdbc.update("UPDATE orders SET delivered_at = ? WHERE id = ?", java.time.LocalDateTime.ofInstant(
                LocalDate.now(berlin).minusDays(14).atStartOfDay(berlin).toInstant(), java.time.ZoneOffset.UTC),
                f.orderId());

        assertThat(item(lookup("198.51.100.8", numberOf(f.orderId()), "customer@it.local"), f.a1())
                .get("withdrawable")).isEqualTo(true);
    }

    @Test
    void deliveredPartiallyReturned_stillWithdrawable_fullyReturned_alreadyReturned() {
        ReturnFixture f = deliveredOrder(null);
        requestReturn(f.customerToken(), f.orderId(), f.a1(), 1);   // 1 of 2 units
        requestReturn(f.customerToken(), f.orderId(), f.a2(), null); // all units
        // Fixed, so that no weekend or holiday moves the end: Monday, 2 March 2099.
        jdbc.update("UPDATE orders SET delivered_at = '2099-03-02 12:00' WHERE id = ?", f.orderId());
        ResponseEntity<Map> r = lookup("198.51.100.5", numberOf(f.orderId()), "customer@it.local");

        assertThat(item(r, f.a1()).get("withdrawable")).isEqualTo(true);
        assertThat(item(r, f.a2()).get("reasonNotWithdrawable")).isEqualTo("ALREADY_RETURNED");
        assertThat(item(r, f.b1()).get("deadline")).isEqualTo("2099-03-16");
    }

    @Test
    void cancelledAndAlreadyWithdrawnItems_haveTheirReasons() {
        Fixture f = paidTwoBrandOrder(null);
        settleCancelledViaJdbc(f.a2());
        long decl = jdbc.queryForObject("INSERT INTO withdrawal_declaration(order_id, email, received_at, ip_hash) "
                + "VALUES (?, 'customer@it.local', now(), 'x') RETURNING id", Long.class, f.orderId());
        jdbc.update("INSERT INTO withdrawal_declaration_item(declaration_id, order_item_id) VALUES (?, ?)", decl, f.a3());
        ResponseEntity<Map> r = lookup("198.51.100.6", numberOf(f.orderId()), "customer@it.local");

        assertThat(item(r, f.a2()).get("reasonNotWithdrawable")).isEqualTo("CANCELLED");
        assertThat(item(r, f.a3()).get("reasonNotWithdrawable")).isEqualTo("ALREADY_WITHDRAWN");
    }

    @Test
    void eleventhLookupFromSameIp_is429() {
        for (int i = 0; i < 10; i++) {
            assertThat(lookup("198.51.100.7", "NOPE-1", "a@b.de").getStatusCode().value()).isEqualTo(404);
        }
        assertThat(lookup("198.51.100.7", "NOPE-1", "a@b.de").getStatusCode().value()).isEqualTo(429);
    }
}
