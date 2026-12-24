package com.enunas.backend.order.integration;

import com.enunas.backend.order.OrderExpiryService;
import com.enunas.backend.user.EmailService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.HttpEntity;
import org.springframework.http.HttpMethod;
import org.springframework.http.ResponseEntity;
import org.springframework.test.context.bean.override.mockito.MockitoBean;

import java.time.LocalDateTime;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.contains;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;

/**
 * Owner decision 2026-12-24: a brand never gets an order that was not really paid, not even its
 * existence. "Really paid" means the order was confirmed as PAID once, whatever happened to it later.
 */
@SuppressWarnings({"rawtypes", "unchecked"})
class BrandUnpaidOrderIntegrationTest extends AbstractItemCancellationIntegrationTest {

    @Autowired OrderExpiryService orderExpiryService;
    @MockitoBean EmailService emailService;

    private String customer, admin, brand, otherBrand;
    private long listing;

    @BeforeEach
    void shop() {
        seedCustomer();
        seedAdmin();
        BrandFixture a = seedBrand("BrandA", "brand-a", "0.18");
        seedBrand("BrandB", "brand-b", "0.18");
        listing = seedListing(a.brand(), a.user(), "119.00", 5);
        customer = login("customer@it.local", "Customer123!");
        admin = login("admin@it.local", "Admin123!");
        brand = login("brand-a@it.local", "Brand123!");
        otherBrand = login("brand-b@it.local", "Brand123!");
    }

    // ===== list =====

    @Test
    void waitingOrder_isOnlySeenByCustomerAndAdmin_untilTheMoneyArrives() {
        long paid = place(null);
        confirmPaid(paid);
        long waiting = place(null);

        assertThat(brandOrderIds()).containsExactly(paid);
        assertThat(brandTotal()).isEqualTo(1);
        assertThat(get(customer, "/orders/" + waiting).getStatusCode().value()).isEqualTo(200);
        assertThat(get(admin, "/admin/orders/" + waiting).getStatusCode().value()).isEqualTo(200);
        assertThat((List<Map>) get(admin, "/admin/orders").getBody().get("content")).hasSize(2);

        confirmPaid(waiting);

        assertThat(brandOrderIds()).containsExactlyInAnyOrder(paid, waiting);
    }

    @Test
    void expiredOrder_staysHidden_evenWhenTheMoneyComesLate() {
        long oid = placeExpired();
        assertThat(brandOrderIds()).isEmpty();

        confirmPaid(oid);

        assertThat(jdbc.queryForObject("SELECT paid_at IS NOT NULL FROM payments WHERE order_id = ?",
                Boolean.class, oid)).as("late money is recorded").isTrue();
        assertThat(brandOrderIds()).isEmpty();
        assertThat(brandTotal()).isZero();
    }

    @Test
    void orderSoldOutAtPayment_staysHidden() {
        long oid = placeSoldOutAtPayment(null);

        assertThat(orderStatus(oid)).isEqualTo("CANCELLED");
        assertThat(brandOrderIds()).isEmpty();
    }

    @Test
    void paidOrder_staysVisible_afterAdminOrItemCancellation() {
        long whole = place(null);
        confirmPaid(whole);
        assertThat(rest.exchange("/admin/orders/" + whole + "/cancel", HttpMethod.POST,
                new HttpEntity<>(Map.of("reason", "CUSTOMER_REQUEST"), auth(admin)), Map.class)
                .getStatusCode().value()).isEqualTo(200);
        long byItem = place(null);
        confirmPaid(byItem);
        assertThat(cancelItems(admin, byItem, List.of(itemIdOf(byItem, listing))).getStatusCode().value()).isEqualTo(200);

        assertThat(orderStatus(whole)).isEqualTo("CANCELLED");
        assertThat(orderStatus(byItem)).isEqualTo("CANCELLED");
        assertThat(brandOrderIds()).containsExactlyInAnyOrder(whole, byItem);
    }

    @Test
    void orderSetToPaidByTheAdmin_isVisible_alsoAfterItIsCancelled() {
        long oid = place(null);
        assertThat(adminSetStatus(admin, oid, "PAID").getStatusCode().value()).isEqualTo(200);
        assertThat(brandOrderIds()).containsExactly(oid);

        jdbc.update("UPDATE orders SET status = 'CANCELLED' WHERE id = ?", oid);
        assertThat(brandOrderIds()).containsExactly(oid);
    }

    /** Production rows from before this rule must not vanish, even if their booking were missing. */
    @Test
    void oldOrderPastPayment_withoutALedgerRow_staysVisible() {
        for (String status : List.of("PAID", "SHIPPED", "DELIVERED", "REFUNDED", "MANUAL_REVIEW")) {
            long oid = place(null);
            jdbc.update("UPDATE orders SET status = ? WHERE id = ?", status, oid);
            assertThat(brandOrderIds()).as(status).contains(oid);
        }
    }

    // ===== actions =====

    @Test
    void actionsOnAnUnpaidOrder_answerLikeAnUnknownOrder() {
        long waiting = place(null);
        long expired = placeExpired();

        for (String token : new String[]{brand, otherBrand}) {
            for (long oid : new long[]{waiting, expired}) {
                assertLikeUnknown(oid, id -> ship(token, id));
                assertLikeUnknown(oid, id -> reportProblem(token, id));
                assertLikeUnknown(oid, id -> rest.exchange("/brand/orders/" + id + "/withdrawal/not-shipped",
                        HttpMethod.POST, new HttpEntity<>(null, auth(token)), Map.class));
            }
        }
        assertThat(orderStatus(waiting)).isEqualTo("PENDING");
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM order_shipments", Integer.class)).isZero();
    }

    @Test
    void actionsOnAPaidOrderOfAnotherBrand_answerLikeAnUnknownOrder() {
        long oid = place(null);
        confirmPaid(oid);

        assertLikeUnknown(oid, id -> ship(otherBrand, id));
        assertLikeUnknown(oid, id -> reportProblem(otherBrand, id));
        assertLikeUnknown(oid, id -> rest.exchange("/brand/orders/" + id + "/withdrawal/not-shipped",
                HttpMethod.POST, new HttpEntity<>(null, auth(otherBrand)), Map.class));
        assertThat(orderStatus(oid)).isEqualTo("PAID");
    }

    private void assertLikeUnknown(long oid, java.util.function.LongFunction<ResponseEntity<Map>> action) {
        long unknown = 999_999L;
        ResponseEntity<Map> real = action.apply(oid);
        ResponseEntity<Map> none = action.apply(unknown);
        assertThat(none.getStatusCode().value()).isEqualTo(404);
        assertThat(real.getStatusCode()).isEqualTo(none.getStatusCode());
        assertThat(real.getBody().keySet()).isEqualTo(none.getBody().keySet());
        assertThat(real.getBody().get("error")).isEqualTo(none.getBody().get("error"));
        assertThat(((String) real.getBody().get("message")).replace("" + oid, "#"))
                .isEqualTo(((String) none.getBody().get("message")).replace("" + unknown, "#"));
    }

    // ===== numbers =====

    @Test
    void brandSeesOnlyPaidUsesOfItsCode_adminSeesReservedOnes() {
        createBrandDiscount(brand, Map.of("code", "MINE10", "percent", 0.10));
        createBrandDiscount(brand, Map.of("code", "UNUSED10", "percent", 0.10));
        confirmPaid(place("MINE10"));
        place("MINE10");
        placeSoldOutAtPayment("MINE10"); // never paid, but its use stays reserved

        assertThat(shownUses(brand, "/brand/discounts", "MINE10")).isEqualTo(1);
        assertThat(shownUses(brand, "/brand/discounts", "UNUSED10")).isZero();
        assertThat(shownUses(admin, "/admin/discounts", "MINE10")).isEqualTo(3);

        long id = jdbc.queryForObject("SELECT id FROM discount_codes WHERE code = 'MINE10'", Long.class);
        ResponseEntity<Map> updated = rest.exchange("/brand/discounts/" + id, HttpMethod.PUT,
                new HttpEntity<>(Map.of("active", false), auth(brand)), Map.class);
        assertThat(updated.getBody().get("usedCount")).isEqualTo(1);
    }

    @Test
    void cancelledPaidOrder_countsAsAUse_untilTheUseIsGivenBack() {
        createBrandDiscount(brand, Map.of("code", "MINE10", "percent", 0.10));
        long givenBack = place("MINE10");
        confirmPaid(givenBack);
        cancelByAdmin(givenBack);
        long stillReserved = place("MINE10");
        confirmPaid(stillReserved);
        // Every cancellation gives the use back today; an old row may not have.
        jdbc.update("UPDATE orders SET status = 'CANCELLED' WHERE id = ?", stillReserved);

        assertThat(shownUses(brand, "/brand/discounts", "MINE10")).isEqualTo(1);
        assertThat(shownUses(admin, "/admin/discounts", "MINE10")).isEqualTo(1);
    }

    // ===== mails =====

    /** Late money sets paidAt, but the order is over: there is nothing left to withdraw from. */
    @Test
    void withdrawalOfACancelledOrder_isRefusedAsCancelled_andMailsNobody() {
        long late = placeExpired();
        confirmPaid(late);
        long cancelledByAdmin = place(null);
        confirmPaid(cancelledByAdmin);
        cancelByAdmin(cancelledByAdmin);

        for (long oid : new long[]{late, cancelledByAdmin}) {
            ResponseEntity<Map> r = withdraw(oid);

            assertThat(r.getStatusCode().value()).isEqualTo(409);
            assertThat(((List<Map>) r.getBody().get("items")).get(0).get("reasonNotWithdrawable")).isEqualTo("CANCELLED");
        }
        verify(emailService, never()).sendPlainTextEmail(anyString(), contains("Widerruf"), anyString());
    }

    @Test
    void withdrawalBeforeTheOrderIsCancelled_leavesTheAdminNothingToRefund() {
        long oid = place(null);
        confirmPaid(oid);
        assertThat(withdraw(oid).getStatusCode().value()).isEqualTo(201);
        Map open = ((List<Map>) get(admin, "/admin/withdrawals").getBody().get("content")).get(0);
        assertThat(open.get("refundOpen")).isEqualTo(true);

        cancelByAdmin(oid);

        Map after = ((List<Map>) get(admin, "/admin/withdrawals").getBody().get("content")).get(0);
        assertThat(after.get("refundOpen")).isEqualTo(false);
    }

    // ===== helpers =====

    private ResponseEntity<Map> withdraw(long oid) {
        return rest.postForEntity("/public/withdrawals", Map.of(
                "orderNumber", orderRow(oid).get("order_number"), "email", "customer@it.local",
                "itemIds", List.of(itemIdOf(oid, listing))), Map.class);
    }

    private void cancelByAdmin(long oid) {
        assertThat(rest.exchange("/admin/orders/" + oid + "/cancel", HttpMethod.POST,
                new HttpEntity<>(Map.of("reason", "CUSTOMER_REQUEST"), auth(admin)), Map.class)
                .getStatusCode().value()).isEqualTo(200);
    }

    private long place(String code) {
        return orderId(postOrder(customer, code, List.of(item(listing, 1))));
    }

    private long placeExpired() {
        long oid = place(null);
        String pid = jdbc.queryForObject("SELECT transaction_id FROM payments WHERE order_id = ?", String.class, oid);
        jdbc.update("UPDATE orders SET created_at = ? WHERE id = ?", LocalDateTime.now().minusMinutes(31), oid);
        mockPaymentStore.setProviderState(pid, "expired", null);
        orderExpiryService.cancelExpiredPendingOrders();
        assertThat(orderStatus(oid)).isEqualTo("CANCELLED");
        return oid;
    }

    private long placeSoldOutAtPayment(String code) {
        long oid = place(code);
        Integer stock = jdbc.queryForObject("SELECT stock_quantity FROM product_variants", Integer.class);
        jdbc.update("UPDATE product_variants SET stock_quantity = 0");
        confirmPaid(oid);
        jdbc.update("UPDATE product_variants SET stock_quantity = ?", stock);
        return oid;
    }

    private ResponseEntity<Map> get(String token, String path) {
        return rest.exchange(path, HttpMethod.GET, new HttpEntity<>(null, auth(token)), Map.class);
    }

    private List<Long> brandOrderIds() {
        return ((List<Map>) get(brand, "/brand/orders").getBody().get("content")).stream()
                .map(o -> ((Number) o.get("id")).longValue()).toList();
    }

    private int brandTotal() {
        Map body = get(brand, "/brand/orders?size=1").getBody();
        Object total = body.containsKey("totalElements") ? body.get("totalElements")
                : ((Map) body.get("page")).get("totalElements");
        return ((Number) total).intValue();
    }

    private int shownUses(String token, String path, String code) {
        List<Map> codes = rest.exchange(path, HttpMethod.GET, new HttpEntity<>(null, auth(token)), List.class).getBody();
        return ((Number) codes.stream().filter(c -> code.equals(c.get("code"))).findFirst().orElseThrow()
                .get("usedCount")).intValue();
    }
}
