package com.enunas.backend.business.excluded;

import com.enunas.backend.business.AbstractBusinessIntegrationTest;
import com.enunas.backend.order.Order;
import com.enunas.backend.order.OrderRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.HttpEntity;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;

import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

class ExcludedOrderIntegrationTest extends AbstractBusinessIntegrationTest {

    private static final String URL = "/admin/business/excluded-orders";

    @Autowired OrderRepository orderRepository;

    private long orderId;

    @BeforeEach
    void order() {
        seedCustomer();
        var brand = seedBrand("Acme", "acme", "0.15");
        long listing = seedListing(brand.brand(), brand.user(), "20.00", 5);
        String token = login("customer@it.local", "Customer123!");
        orderId = orderId(postOrder(token, null, List.of(item(listing, 1))));
        confirmPaid(orderId);
    }

    private ResponseEntity<String> exclude(long id, String reason) {
        return rest.exchange(URL, HttpMethod.POST, admin(Map.of("orderId", id, "reason", reason)), String.class);
    }

    private ResponseEntity<String> restore(long id) {
        return rest.exchange(URL + "/" + id, HttpMethod.DELETE, admin(null), String.class);
    }

    @Test
    void excludeOrder_listsItWithOrderNumber() {
        assertThat(exclude(orderId, "test order").getStatusCode()).isEqualTo(HttpStatus.CREATED);
        String body = rest.exchange(URL, HttpMethod.GET, admin(null), String.class).getBody();
        Order o = orderRepository.findById(orderId).orElseThrow();
        assertThat(body).contains(o.getOrderNumber()).contains("test order").contains("admin@it.local");
    }

    @Test
    void excludeTwice_conflict() {
        exclude(orderId, "x");
        assertThat(exclude(orderId, "x").getStatusCode()).isEqualTo(HttpStatus.CONFLICT);
    }

    @Test
    void excludeUnknownOrder_badRequest() {
        assertThat(exclude(999999L, "x").getStatusCode()).isEqualTo(HttpStatus.BAD_REQUEST);
    }

    @Test
    void restore_removesFromListAndLogsBoth() {
        exclude(orderId, "x");
        assertThat(restore(orderId).getStatusCode()).isEqualTo(HttpStatus.NO_CONTENT);
        assertThat(rest.exchange(URL, HttpMethod.GET, admin(null), String.class).getBody()).isEqualTo("[]");
        assertThat(jdbc.queryForList("SELECT action FROM excluded_order_log ORDER BY id", String.class))
                .containsExactly("EXCLUDE", "RESTORE");
        assertThat(restore(orderId).getStatusCode()).isEqualTo(HttpStatus.BAD_REQUEST);
    }

    @Test
    void excludeLeavesLedgerAndOrderUntouched() {
        int ledger = jdbc.queryForObject("SELECT COUNT(*) FROM ledger_entries", Integer.class);
        var status = orderRepository.findById(orderId).orElseThrow().getStatus();
        exclude(orderId, "x");
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM ledger_entries", Integer.class)).isEqualTo(ledger);
        assertThat(orderRepository.findById(orderId).orElseThrow().getStatus()).isEqualTo(status);
    }

    @Test
    void customerGets403() {
        String token = login("customer@it.local", "Customer123!");
        ResponseEntity<String> r = rest.exchange(URL, HttpMethod.GET, new HttpEntity<>(null, auth(token)), String.class);
        assertThat(r.getStatusCode()).isEqualTo(HttpStatus.FORBIDDEN);
    }
}
