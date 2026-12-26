package com.enunas.backend.order.integration;

import com.enunas.backend.payment.RefundCommand;
import com.enunas.backend.payment.RefundStatusResult;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.http.HttpEntity;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpMethod;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;

import java.math.BigDecimal;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.stream.IntStream;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.startsWith;
import static org.mockito.Mockito.atLeastOnce;
import static org.mockito.Mockito.clearInvocations;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;

/** The brand answers "Nicht versendet" to a withdrawal. The answer is recorded; no money moves. */
class WithdrawalBrandAnswerIntegrationTest extends AbstractReturnRefundIntegrationTest {

    private static int ip;

    private void withdraw(long orderId, Long... itemIds) {
        assertThat(submitWithdrawal(orderId, itemIds).getStatusCode().is2xxSuccessful()).isTrue();
    }

    private ResponseEntity<Map> submitWithdrawal(long orderId, Long... itemIds) {
        HttpHeaders h = new HttpHeaders();
        h.set("X-Forwarded-For", "198.51.100." + (++ip & 255));
        h.setContentType(MediaType.APPLICATION_JSON);
        String number = jdbc.queryForObject("SELECT order_number FROM orders WHERE id = ?", String.class, orderId);
        return rest.exchange("/public/withdrawals", HttpMethod.POST, new HttpEntity<>(
                Map.of("orderNumber", number, "email", "customer@it.local", "itemIds", List.of(itemIds)), h),
                Map.class);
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
        assertThat(shipWithdrawn(f.brandAToken(), f.orderId()).getStatusCode().value()).isEqualTo(200);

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
    void lastOpenBrandConfirmsAfterTheOtherShipped_orderIsShipped() {
        Fixture f = paidTwoBrandOrder(null);
        withdraw(f.orderId(), f.a1(), f.a2(), f.a3());
        assertThat(ship(f.brandBToken(), f.orderId()).getStatusCode().value()).isEqualTo(200);
        assertThat(orderStatus(f.orderId())).isEqualTo("PARTIALLY_SHIPPED");

        assertThat(notShipped(f.brandAToken(), f.orderId()).getStatusCode().value()).isEqualTo(200);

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

    private ResponseEntity<Map> shipWithdrawn(String token, long orderId) {
        return rest.exchange("/brand/orders/" + orderId + "/ship", HttpMethod.POST, new HttpEntity<>(
                Map.of("carrier", "DHL", "trackingNumber", "T-" + orderId, "withdrawnItemsShipped", true),
                auth(token)), Map.class);
    }

    private void returnAddress(String street) {
        jdbc.update("UPDATE brand_partners SET return_recipient = 'Lager A', return_street = ?, "
                + "return_postal_code = '10115', return_city = 'Berlin', address_street = NULL "
                + "WHERE brand_name = 'BrandA'", street);
    }

    private record Mail(String subject, String html) {}

    /** The customer mails sent since the last clearInvocations, expected to be exactly {@code count}. */
    private List<Mail> customerMails(int count) {
        ArgumentCaptor<String> subject = ArgumentCaptor.forClass(String.class);
        ArgumentCaptor<String> html = ArgumentCaptor.forClass(String.class);
        verify(emailService, times(count))
                .sendHtmlEmail(eq("customer@it.local"), subject.capture(), html.capture());
        return IntStream.range(0, count)
                .mapToObj(i -> new Mail(subject.getAllValues().get(i), html.getAllValues().get(i)))
                .toList();
    }

    private static Mail returnMail(List<Mail> mails) {
        return mails.stream().filter(m -> m.subject().endsWith("war schon unterwegs")).findFirst().orElseThrow();
    }

    @Test
    void ship_withOpenWithdrawal_withoutFlag_is409() {
        Fixture f = paidTwoBrandOrder(null);
        withdraw(f.orderId(), f.a1());

        ResponseEntity<Map> r = ship(f.brandAToken(), f.orderId());

        assertThat(r.getStatusCode().value()).isEqualTo(409);
        assertThat(r.getBody().toString()).contains("Widerruf");
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM order_shipments", Integer.class)).isZero();
    }

    @Test
    void ship_withFlag_sendsReturnMailInsteadOfShippingMail() {
        Fixture f = paidTwoBrandOrder(null);
        returnAddress("Lagerweg 7");
        withdraw(f.orderId(), f.a1(), f.a2(), f.a3());
        clearInvocations(emailService);

        assertThat(shipWithdrawn(f.brandAToken(), f.orderId()).getStatusCode().value()).isEqualTo(200);

        Mail mail = customerMails(1).get(0);
        assertThat(mail.subject()).contains("war schon unterwegs").doesNotContain("ist unterwegs");
        assertThat(mail.html()).contains("T-" + f.orderId(), "Lager A", "Lagerweg 7", "10115 Berlin");
        assertThat(mail.html())
                .contains("oder du nachgewiesen hast, dass du sie abgeschickt hast",
                        "Die direkten Kosten der Rücksendung trägst du.")
                .doesNotContain("mehrerer Marken");
        verify(paymentProvider, never()).refundPayment(any());
    }

    @Test
    void ship_mixedOrder_sendsBoth() {
        Fixture f = paidTwoBrandOrder(null);
        withdraw(f.orderId(), f.a1());
        clearInvocations(emailService);

        assertThat(shipWithdrawn(f.brandAToken(), f.orderId()).getStatusCode().value()).isEqualTo(200);

        List<Mail> mails = customerMails(2);
        Mail back = returnMail(mails);
        Mail normal = mails.stream().filter(m -> m != back).findFirst().orElseThrow();
        assertThat(back.html()).contains(productName(f.a1())).doesNotContain(productName(f.a2()));
        assertThat(normal.html()).contains(productName(f.a2())).doesNotContain(productName(f.a1()));
    }

    @Test
    void ship_openWithdrawalOfAnotherBrand_isNotStillToShip() {
        Fixture f = paidTwoBrandOrder(null);
        withdraw(f.orderId(), f.b1());
        clearInvocations(emailService);

        assertThat(ship(f.brandAToken(), f.orderId()).getStatusCode().value()).isEqualTo(200);

        assertThat(customerMails(1).get(0).html())
                .contains("Deine Bestellung ist unterwegs").doesNotContain("Ein Teil deiner Bestellung");
    }

    @Test
    void ship_whileAnotherBrandHasAWithdrawnAndANormalItem_saysPart() {
        Fixture f = paidTwoBrandOrder(null);
        withdraw(f.orderId(), f.a1()); // a2 and a3 still have to be shipped
        clearInvocations(emailService);

        assertThat(ship(f.brandBToken(), f.orderId()).getStatusCode().value()).isEqualTo(200);

        assertThat(customerMails(1).get(0).html())
                .contains("Ein Teil deiner Bestellung ist unterwegs").doesNotContain("Deine Bestellung ist unterwegs");
    }

    @Test
    void ship_brandWithoutReturnAddress_namesInfoAddress() {
        Fixture f = paidTwoBrandOrder(null);
        returnAddress(null);
        withdraw(f.orderId(), f.a1(), f.a2(), f.a3());
        clearInvocations(emailService);

        assertThat(shipWithdrawn(f.brandAToken(), f.orderId()).getStatusCode().value()).isEqualTo(200);

        assertThat(customerMails(1).get(0).html())
                .containsPattern("Schreib uns an <a [^>]*href=\"mailto:info@enunas\\.com\"[^>]*>info@enunas\\.com</a>, wir nennen dir")
                .doesNotContain(">Rücksendeadresse<", "Lager A");
    }

    @Test
    void adminMarksShipped_sendsReturnMail_andSkipsConfirmedItems() {
        Fixture f = paidTwoBrandOrder(null);
        withdraw(f.orderId(), f.a1());
        assertThat(notShipped(f.brandAToken(), f.orderId()).getStatusCode().value()).isEqualTo(200);
        withdraw(f.orderId(), f.a2());
        clearInvocations(emailService);

        assertThat(adminSetStatus(f.adminToken(), f.orderId(), "SHIPPED").getStatusCode().value()).isEqualTo(200);

        List<Mail> mails = customerMails(3); // brand A: return + shipping, brand B: shipping
        assertThat(mails).allSatisfy(m -> assertThat(m.html())
                .doesNotContain(productName(f.a1())).doesNotContain(">null<"));
        assertThat(returnMail(mails).html())
                .contains(productName(f.a2()), "keine Nummer vor").doesNotContain(productName(f.a3()));
        assertThat(mails.stream().filter(m -> !m.subject().endsWith("war schon unterwegs")))
                .noneMatch(m -> m.html().contains(productName(f.a2())));
    }

    @Test
    void ship_withFlagButNothingOpen_is409() {
        Fixture f = paidTwoBrandOrder(null);
        withdraw(f.orderId(), f.a1());
        assertThat(notShipped(f.brandAToken(), f.orderId()).getStatusCode().value()).isEqualTo(200);

        ResponseEntity<Map> r = shipWithdrawn(f.brandAToken(), f.orderId());

        assertThat(r.getStatusCode().value()).isEqualTo(409);
        assertThat(r.getBody().toString()).contains("kein offener Widerruf");
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM order_shipments", Integer.class)).isZero();

        assertThat(ship(f.brandAToken(), f.orderId()).getStatusCode().value()).isEqualTo(200);
    }

    @Test
    void adminMarksShipped_skipsBrandWithAllItemsConfirmed() {
        Fixture f = paidTwoBrandOrder(null);
        withdraw(f.orderId(), f.a1(), f.a2(), f.a3());
        assertThat(notShipped(f.brandAToken(), f.orderId()).getStatusCode().value()).isEqualTo(200);
        clearInvocations(emailService);

        assertThat(adminSetStatus(f.adminToken(), f.orderId(), "SHIPPED").getStatusCode().value()).isEqualTo(200);

        assertThat(jdbc.queryForList("SELECT b.brand_name FROM order_shipments s "
                + "JOIN brand_partners b ON b.id = s.brand_partner_id", String.class)).containsExactly("BrandB");
        assertThat(customerMails(1).get(0).html()).contains(productName(f.b1()));
    }

    /** Order number plus email is all the public withdrawal form asks for, so a brand must not get the email. */
    @Test
    void brandResponses_carryNoBuyerEmail_adminAndCustomerKeepIt() {
        Fixture f = paidTwoBrandOrder(null);
        withdraw(f.orderId(), f.a1());

        for (ResponseEntity<Map> r : List.of(
                get("/brand/orders", f.brandAToken()),
                notShipped(f.brandAToken(), f.orderId()),
                rest.exchange("/brand/orders/" + f.orderId() + "/problem", HttpMethod.POST,
                        new HttpEntity<>(Map.of("description", "Karton fehlt"), auth(f.brandAToken())), Map.class),
                ship(f.brandAToken(), f.orderId()))) {
            assertThat(r.getStatusCode().value()).isEqualTo(200);
            assertThat(r.getBody().toString()).contains("orderNumber").doesNotContain("customer@it.local");
        }
        assertThat(get("/orders/" + f.orderId(), f.customerToken()).getBody())
                .containsEntry("buyerEmail", "customer@it.local");
        assertThat(get("/admin/orders/" + f.orderId(), f.adminToken()).getBody())
                .containsEntry("buyerEmail", "customer@it.local");
    }

    // ---- The return for withdrawn items opens by itself ----

    private int returnCount(long orderId) {
        return jdbc.queryForObject("SELECT COUNT(*) FROM returns WHERE order_id = ?", Integer.class, orderId);
    }

    private int declarations(long orderId) {
        return jdbc.queryForObject("SELECT COUNT(*) FROM withdrawal_declaration WHERE order_id = ?",
                Integer.class, orderId);
    }

    private List<Long> itemsOnReturn(String returnNumber) {
        return jdbc.queryForList("SELECT ri.order_item_id FROM return_items ri JOIN returns r "
                + "ON r.id = ri.return_order_id WHERE r.return_number = ?", Long.class, returnNumber);
    }

    private ResponseEntity<Map> deliver(String adminToken, long orderId) {
        return adminSetStatus(adminToken, orderId, "DELIVERED");
    }

    /** Delivered order whose brand A has a running, already approved return for a1. */
    private String approvedReturnForA1(ReturnFixture f) {
        assertThat(requestReturn(f.customerToken(), f.orderId(), f.a1(), null).getStatusCode().value())
                .isEqualTo(200);
        String rn = returnNumberOf(f.orderId(), f.brandAId());
        assertThat(approve(f.adminToken(), rn).getStatusCode().value()).isEqualTo(200);
        return rn;
    }

    /** Brand receives the return and the admin releases the refund; the provider then answers {@code result}. */
    private void refundRunningReturn(ReturnFixture f, String rn, RefundStatusResult.Status result) {
        int before = returnCount(f.orderId());
        assertThat(brandReceive(f.brandAToken(), rn).getStatusCode().value()).isEqualTo(200);
        mockPaymentStore.forceNextRefundStatus(RefundStatusResult.Status.PROCESSING);
        assertThat(releaseRefund(f.adminToken(), rn, null).getStatusCode().value()).isEqualTo(200);
        assertThat(returnCount(f.orderId())).isEqualTo(before);
        mockPaymentStore.setRefundStatus((String) returnRow(rn).get("refund_transaction_id"), result);
        confirmRefunds(f.orderId());
    }

    @Test
    void delivered_opensOneReturnPerBrandForWithdrawnShippedItems() {
        Fixture f = paidTwoBrandOrder(null);
        assertThat(ship(f.brandAToken(), f.orderId()).getStatusCode().value()).isEqualTo(200);
        assertThat(ship(f.brandBToken(), f.orderId()).getStatusCode().value()).isEqualTo(200);
        withdraw(f.orderId(), f.a1(), f.a2(), f.b1());
        assertThat(returnCount(f.orderId())).isZero();

        ResponseEntity<Map> r = deliver(f.adminToken(), f.orderId());

        assertThat(r.getStatusCode().value()).isEqualTo(200);
        assertThat(r.getBody()).containsEntry("status", "RETURN_REQUESTED");
        assertThat(orderStatus(f.orderId())).isEqualTo("RETURN_REQUESTED");
        assertThat(orderRow(f.orderId()).get("delivered_at")).isNotNull();
        assertThat(returnCount(f.orderId())).isEqualTo(2);
        String rnA = returnNumberOf(f.orderId(), f.brandAId());
        String rnB = returnNumberOf(f.orderId(), f.brandBId());
        assertThat(List.of(returnRow(rnA), returnRow(rnB))).allSatisfy(row -> assertThat(row)
                .containsEntry("status", "REQUESTED").containsEntry("reason", "WITHDRAWAL"));
        assertThat(itemsOnReturn(rnA)).containsExactlyInAnyOrder(f.a1(), f.a2());
        assertThat(itemsOnReturn(rnB)).containsExactly(f.b1());
    }

    @Test
    void delivered_withoutWithdrawal_opensNone() {
        Fixture f = paidTwoBrandOrder(null);
        assertThat(adminSetStatus(f.adminToken(), f.orderId(), "SHIPPED").getStatusCode().value()).isEqualTo(200);

        assertThat(deliver(f.adminToken(), f.orderId()).getStatusCode().value()).isEqualTo(200);

        assertThat(orderStatus(f.orderId())).isEqualTo("DELIVERED");
        assertThat(returnCount(f.orderId())).isZero();
    }

    @Test
    void delivered_leavesConfirmedItemsOut() {
        Fixture f = paidTwoBrandOrder(null);
        withdraw(f.orderId(), f.a1());
        assertThat(notShipped(f.brandAToken(), f.orderId()).getStatusCode().value()).isEqualTo(200);
        withdraw(f.orderId(), f.a2());
        assertThat(shipWithdrawn(f.brandAToken(), f.orderId()).getStatusCode().value()).isEqualTo(200);
        assertThat(ship(f.brandBToken(), f.orderId()).getStatusCode().value()).isEqualTo(200);

        assertThat(deliver(f.adminToken(), f.orderId()).getStatusCode().value()).isEqualTo(200);

        assertThat(returnCount(f.orderId())).isEqualTo(1);
        assertThat(itemsOnReturn(returnNumberOf(f.orderId(), f.brandAId()))).containsExactly(f.a2());
    }

    @Test
    void delivered_leavesRefundedItemsOut() {
        Fixture f = paidTwoBrandOrder(null);
        withdraw(f.orderId(), f.a1(), f.a2());
        settleCancelledViaJdbc(f.a1());
        assertThat(shipWithdrawn(f.brandAToken(), f.orderId()).getStatusCode().value()).isEqualTo(200);
        assertThat(ship(f.brandBToken(), f.orderId()).getStatusCode().value()).isEqualTo(200);

        assertThat(deliver(f.adminToken(), f.orderId()).getStatusCode().value()).isEqualTo(200);

        assertThat(returnCount(f.orderId())).isEqualTo(1);
        assertThat(itemsOnReturn(returnNumberOf(f.orderId(), f.brandAId()))).containsExactly(f.a2());
    }

    @Test
    void delivered_twice_opensNoSecondReturn() {
        Fixture f = paidTwoBrandOrder(null);
        assertThat(adminSetStatus(f.adminToken(), f.orderId(), "SHIPPED").getStatusCode().value()).isEqualTo(200);
        withdraw(f.orderId(), f.a1());
        assertThat(deliver(f.adminToken(), f.orderId()).getStatusCode().value()).isEqualTo(200);

        assertThat(deliver(f.adminToken(), f.orderId()).getStatusCode().value()).isEqualTo(409);

        assertThat(returnCount(f.orderId())).isEqualTo(1);
    }

    @Test
    void withdrawal_whileReturnOfSameBrandIsApproved_isStored() {
        ReturnFixture f = deliveredOrder(null);
        String running = approvedReturnForA1(f);
        clearInvocations(emailService);

        ResponseEntity<Map> r = submitWithdrawal(f.orderId(), f.a2());

        assertThat(r.getStatusCode().value()).isEqualTo(201);
        assertThat((List<?>) r.getBody().get("returnNumbers")).isEmpty();
        assertThat(declarations(f.orderId())).isEqualTo(1);
        verify(emailService).sendPlainTextEmailReliably(eq("withdrawal-customer"), anyString(),
                eq("customer@it.local"), startsWith("Eingangsbestätigung deines Widerrufs"), anyString());
        assertThat(returnCount(f.orderId())).isEqualTo(1);
        assertThat(returnRow(running)).containsEntry("status", "APPROVED");
        assertThat(itemsOnReturn(running)).containsExactly(f.a1());
    }

    @Test
    void withdrawal_whileAReturnRuns_adminMailNamesOnlyTheOpenedReturn() {
        ReturnFixture f = deliveredOrder(null);
        approvedReturnForA1(f);
        clearInvocations(emailService);

        withdraw(f.orderId(), f.a2(), f.b1());

        ArgumentCaptor<String> mail = ArgumentCaptor.forClass(String.class);
        verify(emailService).sendPlainTextEmail(eq("seed-admin@test.local"), startsWith("Widerruf eingegangen"),
                mail.capture());
        assertThat(adminMailLine(mail.getValue(), f.a2()))
                .contains("sobald die laufende erstattet ist").doesNotContain("Retoure wurde angelegt");
        assertThat(adminMailLine(mail.getValue(), f.b1())).contains("Retoure wurde angelegt");
    }

    private String adminMailLine(String mail, long itemId) {
        String brand = jdbc.queryForObject("SELECT brand_snapshot_name FROM order_items WHERE id = ?", String.class, itemId);
        return mail.lines().filter(l -> l.startsWith("- ") && l.contains(brand)).findFirst().orElseThrow();
    }

    @Test
    void withdrawal_overTwoBrands_opensOnlyTheFreeOne() {
        ReturnFixture f = deliveredOrder(null);
        String running = approvedReturnForA1(f);

        ResponseEntity<Map> r = submitWithdrawal(f.orderId(), f.a2(), f.b1());

        assertThat(r.getStatusCode().value()).isEqualTo(201);
        assertThat(returnCount(f.orderId())).isEqualTo(2);
        String rnB = returnNumberOf(f.orderId(), f.brandBId());
        assertThat(r.getBody()).containsEntry("returnNumbers", List.of(rnB));
        assertThat(itemsOnReturn(rnB)).containsExactly(f.b1());
        assertThat(itemsOnReturn(running)).containsExactly(f.a1());
    }

    @Test
    void customersOwnReturn_whileOneRuns_isStill409() {
        ReturnFixture f = deliveredOrder(null);
        approvedReturnForA1(f);

        assertThat(requestReturn(f.customerToken(), f.orderId(), f.a2(), null).getStatusCode().value())
                .isEqualTo(409);

        assertThat(declarations(f.orderId())).isZero();
        assertThat(returnCount(f.orderId())).isEqualTo(1);
    }

    @Test
    void runningReturnRefunded_opensTheWaitingOne() {
        ReturnFixture f = deliveredOrder(null);
        String running = approvedReturnForA1(f);
        withdraw(f.orderId(), f.a2());

        refundRunningReturn(f, running, RefundStatusResult.Status.REFUNDED);

        assertThat(returnRow(running)).containsEntry("status", "REFUNDED");
        assertThat(returnCount(f.orderId())).isEqualTo(2);
        String waiting = returnNumberOf(f.orderId(), f.brandAId());
        assertThat(waiting).isNotEqualTo(running);
        assertThat(returnRow(waiting)).containsEntry("status", "REQUESTED").containsEntry("reason", "WITHDRAWAL");
        assertThat(itemsOnReturn(waiting)).containsExactly(f.a2());
        assertThat(orderStatus(f.orderId())).isEqualTo("RETURN_REQUESTED");

        confirmRefunds(f.orderId());

        assertThat(returnCount(f.orderId())).isEqualTo(2);
        verify(paymentProvider, times(1)).refundPayment(any());

        // The withdrawn item is now fully returned: its own refund must go through and open nothing more.
        assertThat(approve(f.adminToken(), waiting).getStatusCode().value()).isEqualTo(200);
        refundRunningReturn(f, waiting, RefundStatusResult.Status.REFUNDED);

        assertThat(returnRow(waiting)).containsEntry("status", "REFUNDED");
        assertThat(returnCount(f.orderId())).isEqualTo(2);
        ArgumentCaptor<RefundCommand> sent = ArgumentCaptor.forClass(RefundCommand.class);
        verify(paymentProvider, times(2)).refundPayment(sent.capture());
        // All of brand A's goods (2 x 119.00 + 59.50) and its shipping once.
        assertThat(sent.getAllValues().stream().map(RefundCommand::amount).reduce(BigDecimal.ZERO, BigDecimal::add))
                .isEqualByComparingTo(new BigDecimal("297.50").add(shippingOf(f.orderId(), f.brandAId())));
    }

    @Test
    void runningReturnOfOneUnitRefunded_opensTheReturnForTheOtherUnit() {
        ReturnFixture f = deliveredOrder(null);
        assertThat(requestReturn(f.customerToken(), f.orderId(), f.a1(), 1).getStatusCode().value()).isEqualTo(200);
        String running = returnNumberOf(f.orderId(), f.brandAId());
        assertThat(approve(f.adminToken(), running).getStatusCode().value()).isEqualTo(200);
        withdraw(f.orderId(), f.a1());

        refundRunningReturn(f, running, RefundStatusResult.Status.REFUNDED);

        assertThat(returnCount(f.orderId())).isEqualTo(2);
        String waiting = returnNumberOf(f.orderId(), f.brandAId());
        assertThat(itemsOnReturn(waiting)).containsExactly(f.a1());
        assertThat(quantityOnReturn(waiting, f.a1())).isEqualTo(1);
    }

    @Test
    void runningReturnRefundFails_opensNothing() {
        ReturnFixture f = deliveredOrder(null);
        String running = approvedReturnForA1(f);
        withdraw(f.orderId(), f.a2());

        refundRunningReturn(f, running, RefundStatusResult.Status.FAILED);

        assertThat(returnRow(running)).containsEntry("refund_state", "FAILED");
        assertThat(returnCount(f.orderId())).isEqualTo(1);
    }

    @Test
    void deliveryAndWithdrawalAtOnce_openOneReturn() throws Exception {
        ReturnFixture f = deliveredOrder(null); // a1 has two units; put the order back on its way
        jdbc.update("UPDATE orders SET status = 'SHIPPED', delivered_at = NULL WHERE id = ?", f.orderId());

        ExecutorService pool = Executors.newFixedThreadPool(2);
        try {
            CountDownLatch start = new CountDownLatch(1);
            Future<Integer> delivery = pool.submit(() -> {
                start.await();
                return deliver(f.adminToken(), f.orderId()).getStatusCode().value();
            });
            Future<Integer> withdrawal = pool.submit(() -> {
                start.await();
                return submitWithdrawal(f.orderId(), f.a1()).getStatusCode().value();
            });
            start.countDown();
            assertThat(delivery.get(30, TimeUnit.SECONDS)).isEqualTo(200);
            assertThat(withdrawal.get(30, TimeUnit.SECONDS)).isEqualTo(201);
        } finally {
            pool.shutdownNow();
        }

        assertThat(returnCount(f.orderId())).isEqualTo(1);
        assertThat(quantityOnReturn(returnNumberOf(f.orderId(), f.brandAId()), f.a1())).isEqualTo(2);
    }
}
