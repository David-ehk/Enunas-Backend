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
import java.util.stream.IntStream;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.atLeastOnce;
import static org.mockito.Mockito.clearInvocations;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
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
}
