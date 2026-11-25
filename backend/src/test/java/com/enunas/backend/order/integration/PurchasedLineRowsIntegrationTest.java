package com.enunas.backend.order.integration;

import com.enunas.backend.customer.Customer;
import com.enunas.backend.order.OrderItemRepository;
import com.enunas.backend.order.OrderStatus;
import com.enunas.backend.order.PurchasedLineRow;
import com.enunas.backend.user.Role;
import com.enunas.backend.user.User;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

class PurchasedLineRowsIntegrationTest extends AbstractReturnRefundIntegrationTest {

    @Autowired OrderItemRepository orderItemRepository;

    private long userId(String email) {
        return jdbc.queryForObject("SELECT id FROM users WHERE email = ?", Long.class, email);
    }

    private List<PurchasedLineRow> rows(String email) {
        return orderItemRepository.findPurchasedLineRows(userId(email), OrderStatus.PAID_ORDER_STATUSES);
    }

    private long productIdOf(long itemId) {
        return jdbc.queryForObject("SELECT pv.product_id FROM order_items oi JOIN product_variants pv "
                + "ON pv.id = oi.variant_id WHERE oi.id = ?", Long.class, itemId);
    }

    private PurchasedLineRow rowFor(List<PurchasedLineRow> rows, long itemId) {
        return rows.stream().filter(r -> r.productId() == productIdOf(itemId)).findFirst().orElseThrow();
    }

    @Test
    void paidLine_isReturned_withProductId() {
        ReturnFixture f = deliveredOrder(null);
        List<PurchasedLineRow> rows = rows("customer@it.local");
        assertThat(rows).hasSize(3);
        assertThat(rows).extracting(PurchasedLineRow::productId)
                .containsExactlyInAnyOrder(productIdOf(f.a1()), productIdOf(f.a2()), productIdOf(f.b1()));
        assertThat(rows).allSatisfy(r -> {
            assertThat(r.paidAt()).isNotNull();
            assertThat(r.returnedQuantity()).isZero();
        });
        assertThat(rowFor(rows, f.a1()).quantity()).isEqualTo(2);
    }

    @Test
    void unpaidOrder_excluded() {
        unpaidTwoBrandOrder(null);
        assertThat(rows("customer@it.local")).isEmpty();
    }

    @Test
    void cancelledItem_excluded() {
        Fixture f = paidTwoBrandOrder(null);
        assertThat(rows("customer@it.local")).hasSize(4);
        settleCancelledViaJdbc(f.a1());
        claimViaJdbc(f.b1());
        assertThat(rows("customer@it.local")).extracting(PurchasedLineRow::productId)
                .containsExactlyInAnyOrder(productIdOf(f.a2()), productIdOf(f.a3()))
                .doesNotContain(productIdOf(f.a1()), productIdOf(f.b1()));
    }

    @Test
    void receivedReturn_countsReturnedQuantity() {
        ReturnFixture f = deliveredOrder(null);
        receivedReturn(f, f.a1(), 1);
        List<PurchasedLineRow> rows = rows("customer@it.local");
        assertThat(rowFor(rows, f.a1()).returnedQuantity()).isEqualTo(1);
        assertThat(rowFor(rows, f.a2()).returnedQuantity()).isZero();
    }

    @Test
    void requestedReturn_notCounted() {
        ReturnFixture f = deliveredOrder(null);
        assertThat(requestReturn(f.customerToken(), f.orderId(), f.a1(), 1).getStatusCode().value()).isEqualTo(200);
        assertThat(rowFor(rows("customer@it.local"), f.a1()).returnedQuantity()).isZero();
    }

    @Test
    void otherBuyersLines_excluded() {
        ReturnFixture f = deliveredOrder(null);
        User other = seedUser("other@it.local", "Other123!", Role.CUSTOMER);
        customerRepository.save(Customer.builder().user(other).build());
        BrandFixture c = seedBrand("BrandC", "brand-c", "0.18");
        long listing = seedListing(c.brand(), c.user(), "40.00", 5);
        long otherItem = itemIdOf(orderId(postOrder(login("other@it.local", "Other123!"), null,
                List.of(item(listing, 1)))), listing);
        confirmPaid(jdbc.queryForObject("SELECT order_id FROM order_items WHERE id = ?", Long.class, otherItem));

        assertThat(rows("customer@it.local")).extracting(PurchasedLineRow::productId)
                .containsExactlyInAnyOrder(productIdOf(f.a1()), productIdOf(f.a2()), productIdOf(f.b1()));
        assertThat(rows("other@it.local")).extracting(PurchasedLineRow::productId)
                .containsExactly(productIdOf(otherItem));
    }

    private Object primarySegment(String token) {
        var r = rest.exchange("/storefront/recommendations", org.springframework.http.HttpMethod.GET,
                new org.springframework.http.HttpEntity<>(auth(token)), java.util.Map.class);
        return r.getBody().get("primarySegment");
    }

    @Test
    void fullyReturnedPurchase_stopsDrivingRecommendations() {
        ReturnFixture f = deliveredOrder(null); // a1: 2 x 119.00, b1: 1 x 100.00
        jdbc.update("INSERT INTO product_catalogue_categories (product_id, category) VALUES (?, 'STREETWEAR')", productIdOf(f.a1()));
        jdbc.update("INSERT INTO product_catalogue_categories (product_id, category) VALUES (?, 'CULTURAL')", productIdOf(f.b1()));
        assertThat(primarySegment(f.customerToken())).isEqualTo("streetwear");

        receivedReturn(f, f.a1(), 2);
        assertThat(primarySegment(f.customerToken())).isEqualTo("cultural");
    }

    private void categorise(long itemId, String category) {
        jdbc.update("INSERT INTO product_catalogue_categories (product_id, category) VALUES (?, ?)", productIdOf(itemId), category);
    }

    /**
     * Lines of one order share paidAt, so which of them gets the last-purchase bonus is undefined. A later,
     * near-free ATHLEISURE order takes the bonus instead, leaving the primary segment decided by amounts alone.
     */
    private void laterTinyPurchase(ReturnFixture f) {
        BrandFixture tiny = seedBrand("Tiny", "tiny", "0.18");
        long listing = seedListing(tiny.brand(), tiny.user(), "1.00", 5);
        long oid = orderId(postOrder(f.customerToken(), null, List.of(item(listing, 1))));
        confirmPaid(oid);
        categorise(itemIdOf(oid, listing), "ATHLEISURE");
    }

    @Test
    void partialReturn_keptUnitsStillCount() {
        ReturnFixture f = deliveredOrder(null); // streetwear 2 x 119.00, cultural 100.00
        categorise(f.a1(), "STREETWEAR");
        categorise(f.b1(), "CULTURAL");
        laterTinyPurchase(f);

        receivedReturn(f, f.a1(), 1); // streetwear keeps 119.00 > 100.00
        assertThat(primarySegment(f.customerToken())).isEqualTo("streetwear");
    }

    @Test
    void partialReturn_returnedUnitsStopCounting() {
        ReturnFixture f = deliveredOrder(null); // streetwear 2 x 119.00, cultural 100.00 + 59.50
        categorise(f.a1(), "STREETWEAR");
        categorise(f.a2(), "CULTURAL");
        categorise(f.b1(), "CULTURAL");
        laterTinyPurchase(f);
        assertThat(primarySegment(f.customerToken())).isEqualTo("streetwear"); // 238.00 > 159.50

        receivedReturn(f, f.a1(), 1); // 119.00 < 159.50
        assertThat(primarySegment(f.customerToken())).isEqualTo("cultural");
    }
}
