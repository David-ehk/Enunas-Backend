package com.enunas.backend.order.integration;

import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.http.HttpEntity;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpMethod;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;

import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.atLeastOnce;
import static org.mockito.Mockito.clearInvocations;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;

/** The brand answers "Nicht versendet" to a withdrawal. The answer is recorded; no money moves. */
class WithdrawalBrandAnswerIntegrationTest extends AbstractReturnRefundIntegrationTest {

    private static int ip;

    private void withdraw(long orderId, Long... itemIds) {
        HttpHeaders h = new HttpHeaders();
        h.set("X-Forwarded-For", "198.51.100." + (++ip & 255));
        h.setContentType(MediaType.APPLICATION_JSON);
        String number = jdbc.queryForObject("SELECT order_number FROM orders WHERE id = ?", String.class, orderId);
        assertThat(rest.exchange("/public/withdrawals", HttpMethod.POST, new HttpEntity<>(
                Map.of("orderNumber", number, "email", "customer@it.local", "itemIds", List.of(itemIds)), h),
                Map.class).getStatusCode().is2xxSuccessful()).isTrue();
    }

    private ResponseEntity<Map> notShipped(String token, long orderId) {
        return rest.exchange("/brand/orders/" + orderId + "/withdrawal/not-shipped", HttpMethod.POST,
                new HttpEntity<>(null, auth(token)), Map.class);
    }

    private ResponseEntity<Map> get(String path, String token) {
        return rest.exchange(path, HttpMethod.GET, new HttpEntity<>(null, auth(token)), Map.class);
    }

    private boolean confirmed(long itemId) {
        return jdbc.queryForObject("SELECT not_shipped_confirmed_at IS NOT NULL FROM order_items WHERE id = ?",
                Boolean.class, itemId);
    }

    @SuppressWarnings("unchecked")
    private Map<String, Object> itemIn(Map<?, ?> order, long itemId) {
        return ((List<Map<String, Object>>) order.get("items")).stream()
                .filter(i -> ((Number) i.get("id")).longValue() == itemId)
                .findFirst().orElseThrow();
    }

    @Test
    @SuppressWarnings("unchecked")
    void notShipped_marksOnlyThisBrandsOpenItems_andMovesNoMoney() {
        Fixture f = paidTwoBrandOrder(null);
        withdraw(f.orderId(), f.a1(), f.b1());

        ResponseEntity<Map> r = notShipped(f.brandAToken(), f.orderId());

        assertThat(r.getStatusCode().value()).isEqualTo(200);
        assertThat(confirmed(f.a1())).isTrue();
        assertThat(confirmed(f.a2())).isFalse();
        assertThat(confirmed(f.b1())).isFalse();
        verify(paymentProvider, never()).refundPayment(any());
        assertThat(itemRow(f.a1()).get("cancelled_at")).isNull();
        assertThat(orderStatus(f.orderId())).isEqualTo("PAID");
        assertThat(itemIn(r.getBody(), f.a1()))
                .containsEntry("withdrawn", true).containsEntry("notShippedConfirmed", true);
        assertThat(itemIn(r.getBody(), f.a2()))
                .containsEntry("withdrawn", false).containsEntry("notShippedConfirmed", false);
        assertThat((List<Map<String, Object>>) r.getBody().get("items"))
                .extracting(i -> ((Number) i.get("id")).longValue())
                .containsExactlyInAnyOrder(f.a1(), f.a2(), f.a3());

        // customer and admin views, single and list
        for (Map<?, ?> view : List.of(
                get("/orders/" + f.orderId(), f.customerToken()).getBody(),
                get("/admin/orders/" + f.orderId(), f.adminToken()).getBody(),
                (Map<?, ?>) ((List<?>) get("/orders/me", f.customerToken()).getBody().get("content")).get(0),
                (Map<?, ?>) ((List<?>) get("/admin/orders", f.adminToken()).getBody().get("content")).get(0))) {
            assertThat(itemIn(view, f.a1()))
                    .containsEntry("withdrawn", true).containsEntry("notShippedConfirmed", true);
            assertThat(itemIn(view, f.b1()))
                    .containsEntry("withdrawn", true).containsEntry("notShippedConfirmed", false);
        }
        Map<?, ?> brandList = (Map<?, ?>) ((List<?>) get("/brand/orders", f.brandBToken()).getBody()
                .get("content")).get(0);
        assertThat(itemIn(brandList, f.b1())).containsEntry("withdrawn", true);
    }

    @Test
    void notShipped_twice_is409() {
        Fixture f = paidTwoBrandOrder(null);
        withdraw(f.orderId(), f.a1());
        assertThat(notShipped(f.brandAToken(), f.orderId()).getStatusCode().value()).isEqualTo(200);

        assertThat(notShipped(f.brandAToken(), f.orderId()).getStatusCode().value()).isEqualTo(409);
    }

    @Test
    void notShipped_withoutWithdrawal_is409() {
        Fixture f = paidTwoBrandOrder(null);
        withdraw(f.orderId(), f.b1());

        assertThat(notShipped(f.brandAToken(), f.orderId()).getStatusCode().value()).isEqualTo(409);
        assertThat(confirmed(f.a1())).isFalse();
    }

    @Test
    void notShipped_afterShipping_is409() {
        Fixture f = paidTwoBrandOrder(null);
        withdraw(f.orderId(), f.a1());
        assertThat(ship(f.brandAToken(), f.orderId()).getStatusCode().value()).isEqualTo(200);

        assertThat(notShipped(f.brandAToken(), f.orderId()).getStatusCode().value()).isEqualTo(409);
        assertThat(confirmed(f.a1())).isFalse();
    }

    @Test
    void notShipped_foreignBrand_isRefused() {
        Fixture f = paidTwoBrandOrder(null);
        withdraw(f.orderId(), f.a1());
        seedBrand("BrandC", "brand-c", "0.18");
        String brandC = login("brand-c@it.local", "Brand123!");
        int shipStatus = ship(brandC, f.orderId()).getStatusCode().value();

        assertThat(notShipped(brandC, f.orderId()).getStatusCode().value()).isEqualTo(shipStatus).isNotEqualTo(200);
        assertThat(confirmed(f.a1())).isFalse();
    }

    @Test
    void notShipped_asCustomer_is403() {
        Fixture f = paidTwoBrandOrder(null);
        withdraw(f.orderId(), f.a1());

        assertThat(notShipped(f.customerToken(), f.orderId()).getStatusCode().value()).isEqualTo(403);
        assertThat(confirmed(f.a1())).isFalse();
    }

    @Test
    void allItemsConfirmed_shipIs409() {
        Fixture f = paidTwoBrandOrder(null);
        withdraw(f.orderId(), f.a1(), f.a2(), f.a3());
        assertThat(notShipped(f.brandAToken(), f.orderId()).getStatusCode().value()).isEqualTo(200);

        assertThat(ship(f.brandAToken(), f.orderId()).getStatusCode().value()).isEqualTo(409);
    }

    @Test
    void restCanStillBeShipped() {
        Fixture f = paidTwoBrandOrder(null);
        withdraw(f.orderId(), f.a1());
        assertThat(notShipped(f.brandAToken(), f.orderId()).getStatusCode().value()).isEqualTo(200);
        clearInvocations(emailService);

        assertThat(ship(f.brandAToken(), f.orderId()).getStatusCode().value()).isEqualTo(200);

        ArgumentCaptor<String> html = ArgumentCaptor.forClass(String.class);
        verify(emailService, atLeastOnce()).sendHtmlEmail(eq("customer@it.local"), anyString(), html.capture());
        assertThat(html.getValue()).contains(productName(f.a2())).doesNotContain(productName(f.a1()));
    }

    @Test
    void confirmedBrandDoesNotHoldUpTheOrder() {
        Fixture f = paidTwoBrandOrder(null);
        withdraw(f.orderId(), f.a1(), f.a2(), f.a3());
        assertThat(notShipped(f.brandAToken(), f.orderId()).getStatusCode().value()).isEqualTo(200);

        assertThat(ship(f.brandBToken(), f.orderId()).getStatusCode().value()).isEqualTo(200);

        assertThat(orderStatus(f.orderId())).isEqualTo("SHIPPED");
    }

    @Test
    void confirmedItem_cannotBeReturned() {
        Fixture f = paidTwoBrandOrder(null);
        withdraw(f.orderId(), f.a1());
        assertThat(notShipped(f.brandAToken(), f.orderId()).getStatusCode().value()).isEqualTo(200);
        assertThat(ship(f.brandAToken(), f.orderId()).getStatusCode().value()).isEqualTo(200);
        assertThat(ship(f.brandBToken(), f.orderId()).getStatusCode().value()).isEqualTo(200);
        assertThat(adminSetStatus(f.adminToken(), f.orderId(), "DELIVERED").getStatusCode().value()).isEqualTo(200);

        assertThat(requestReturn(f.customerToken(), f.orderId(), f.a1(), null).getStatusCode().value())
                .isEqualTo(409);
        assertThat(requestReturn(f.customerToken(), f.orderId(), null, null).getStatusCode().is2xxSuccessful())
                .isTrue();
        assertThat(jdbc.queryForList("SELECT order_item_id FROM return_items", Long.class))
                .containsExactlyInAnyOrder(f.a2(), f.a3(), f.b1());
    }
}
