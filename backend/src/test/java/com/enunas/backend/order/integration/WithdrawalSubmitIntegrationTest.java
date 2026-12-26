package com.enunas.backend.order.integration;

import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.http.HttpEntity;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpMethod;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.test.context.TestPropertySource;

import java.sql.Timestamp;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.atLeastOnce;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;

@TestPropertySource(properties = {"app.rate-limit.enabled=true", "app.rate-limit.rules.login.limit=1000",
        "app.rate-limit.rules.checkout.limit=1000"})
@SuppressWarnings({"rawtypes", "unchecked"})
class WithdrawalSubmitIntegrationTest extends AbstractReturnRefundIntegrationTest {

    private ResponseEntity<Map> submit(String ip, long orderId, List<Long> itemIds) {
        return submit(ip, orderId, itemIds, null);
    }

    private ResponseEntity<Map> submit(String ip, long orderId, List<Long> itemIds, String note) {
        HttpHeaders h = new HttpHeaders();
        h.set("X-Forwarded-For", ip);
        h.setContentType(MediaType.APPLICATION_JSON);
        Map<String, Object> body = new HashMap<>(
                Map.of("orderNumber", numberOf(orderId), "email", "customer@it.local", "itemIds", itemIds));
        if (note != null) body.put("note", note);
        return rest.exchange("/public/withdrawals", HttpMethod.POST, new HttpEntity<>(body, h), Map.class);
    }

    private String numberOf(long orderId) {
        return jdbc.queryForObject("SELECT order_number FROM orders WHERE id = ?", String.class, orderId);
    }

    private boolean cancelled(long itemId) {
        return jdbc.queryForObject("SELECT cancelled_at IS NOT NULL AND refund_transaction_id IS NOT NULL "
                + "FROM order_items WHERE id = ?", Boolean.class, itemId);
    }

    private int declarations(long orderId) {
        return jdbc.queryForObject("SELECT count(*) FROM withdrawal_declaration WHERE order_id = ?",
                Integer.class, orderId);
    }

    private List<String> sentSubjects() {
        ArgumentCaptor<String> subject = ArgumentCaptor.forClass(String.class);
        verify(emailService, atLeastOnce()).sendPlainTextEmail(anyString(), subject.capture(), anyString());
        verify(emailService, atLeastOnce()).sendPlainTextEmailReliably(
                anyString(), anyString(), anyString(), subject.capture(), anyString());
        return subject.getAllValues();
    }

    private String bodyOfSubjectStartingWith(String prefix) {
        ArgumentCaptor<String> subject = ArgumentCaptor.forClass(String.class);
        ArgumentCaptor<String> body = ArgumentCaptor.forClass(String.class);
        verify(emailService, atLeastOnce()).sendPlainTextEmail(anyString(), subject.capture(), body.capture());
        verify(emailService, atLeastOnce()).sendPlainTextEmailReliably(
                anyString(), anyString(), anyString(), subject.capture(), body.capture());
        for (int i = 0; i < subject.getAllValues().size(); i++) {
            if (subject.getAllValues().get(i).startsWith(prefix)) return body.getAllValues().get(i);
        }
        throw new AssertionError("no email with subject " + prefix + " in " + subject.getAllValues());
    }

    @Test
    void notShippedItem_isRecordedButNotRefunded_andEmailsGoOut() {
        // The brand may have shipped without entering it yet: refunding now could lose item and money.
        Fixture f = paidTwoBrandOrder(null);
        ResponseEntity<Map> r = submit("203.0.113.1", f.orderId(), List.of(f.a1()));

        assertThat(r.getStatusCode().value()).isEqualTo(201);
        assertThat(r.getBody()).doesNotContainKey("cancelledItemIds");
        assertThat(cancelled(f.a1())).isFalse();
        verify(paymentProvider, never()).refundPayment(any());
        assertThat(declarations(f.orderId())).isEqualTo(1);

        Timestamp receivedAt = jdbc.queryForObject(
                "SELECT received_at FROM withdrawal_declaration WHERE order_id = ?", Timestamp.class, f.orderId());
        String berlin = DateTimeFormatter.ofPattern("dd.MM.yyyy HH:mm 'Uhr'")
                .format(receivedAt.toInstant().atZone(ZoneId.of("Europe/Berlin")));
        String receipt = bodyOfSubjectStartingWith("Eingangsbestätigung deines Widerrufs");
        assertThat(receipt).contains(berlin).contains(numberOf(f.orderId()));
        assertThat(sentSubjects()).contains("Nicht versenden: Widerruf zu Bestellung " + numberOf(f.orderId()),
                "Widerruf eingegangen: Bestellung " + numberOf(f.orderId()));
        assertThat(bodyOfSubjectStartingWith("Nicht versenden")).contains("Sendungsnummer");
        assertThat(bodyOfSubjectStartingWith("Widerruf eingegangen")).contains("Erstatten");
    }

    @Test
    void receipt_isComplete() {
        ReturnFixture f = deliveredOrder(null);
        jdbc.update("UPDATE brand_partners SET return_recipient = 'Lager A', return_street = 'Lagerweg 2', "
                + "return_postal_code = '20095', return_city = 'Hamburg', return_country = 'DE' WHERE id = ?", f.brandAId());
        jdbc.update("UPDATE brand_partners SET address_street = 'Hofstr. 5', address_postal_code = '10117', "
                + "address_city = 'Berlin' WHERE id = ?", f.brandBId());

        assertThat(submit("203.0.113.30", f.orderId(), List.of(f.a1(), f.b1()), "Zu groß & zu weit")
                .getStatusCode().value()).isEqualTo(201);

        Timestamp receivedAt = jdbc.queryForObject(
                "SELECT received_at FROM withdrawal_declaration WHERE order_id = ?", Timestamp.class, f.orderId());
        String berlin = DateTimeFormatter.ofPattern("dd.MM.yyyy HH:mm 'Uhr'")
                .format(receivedAt.toInstant().atZone(ZoneId.of("Europe/Berlin")));
        ArgumentCaptor<String> body = ArgumentCaptor.forClass(String.class);
        verify(emailService).sendPlainTextEmailReliably(eq("withdrawal-customer"), eq(numberOf(f.orderId())),
                eq("customer@it.local"), eq("Eingangsbestätigung deines Widerrufs"), body.capture());
        assertThat(body.getValue()).isEqualTo("""
                Wir haben deinen Widerruf zu Bestellung %s am %s erhalten.

                Name: John Doe
                E-Mail: customer@it.local

                Betroffene Artikel:

                BrandA
                - %s (Black, M) × 2
                Rücksendeadresse:
                Lager A
                Lagerweg 2
                20095 Hamburg
                DE

                BrandB
                - %s (Black, M) × 1
                Rücksendeadresse:
                Hofstr. 5
                10117 Berlin

                Deine Anmerkung:
                Zu groß & zu weit""".formatted(numberOf(f.orderId()), berlin, productName(f.a1()), productName(f.b1())))
                .doesNotContain(productName(f.a2()));
    }

    private static final String NOTE_WITH_ANGLE_BRACKETS =
            "Größe < M & <b>zu weit</b> <script>alert(1)</script>";

    @Test
    void noteWithAngleBrackets_isStoredAndSentUnchanged() {
        ReturnFixture f = deliveredOrder(null);

        assertThat(submit("203.0.113.33", f.orderId(), List.of(f.a1()), NOTE_WITH_ANGLE_BRACKETS)
                .getStatusCode().value()).isEqualTo(201);

        assertThat(jdbc.queryForList("SELECT note FROM withdrawal_declaration WHERE order_id = ?",
                String.class, f.orderId())).containsExactly(NOTE_WITH_ANGLE_BRACKETS);
        assertThat(bodyOfSubjectStartingWith("Eingangsbestätigung"))
                .endsWith("\n\nDeine Anmerkung:\n" + NOTE_WITH_ANGLE_BRACKETS);
    }

    @Test
    void adminList_returnsNoteWithAngleBracketsUnchanged_asJson() {
        ReturnFixture f = deliveredOrder(null);
        submit("203.0.113.34", f.orderId(), List.of(f.a1()), NOTE_WITH_ANGLE_BRACKETS);

        ResponseEntity<Map> r = rest.exchange("/admin/withdrawals", HttpMethod.GET,
                new HttpEntity<>(null, auth(f.adminToken())), Map.class);

        assertThat(r.getHeaders().getContentType().isCompatibleWith(MediaType.APPLICATION_JSON)).isTrue();
        assertThat((List<Map>) r.getBody().get("content")).extracting(m -> m.get("note"))
                .containsExactly(NOTE_WITH_ANGLE_BRACKETS);
    }

    @Test
    void brandWithoutAddress_namesInfoMail() {
        ReturnFixture f = deliveredOrder(null);
        jdbc.update("UPDATE brand_partners SET address_country = 'DE' WHERE id = ?", f.brandAId());

        submit("203.0.113.31", f.orderId(), List.of(f.a1()));

        assertThat(bodyOfSubjectStartingWith("Eingangsbestätigung")).endsWith("Rücksendeadresse:\n"
                + "Bitte schreib uns an info@enunas.com. Wir nennen dir die Rücksendeadresse.");
    }

    @Test
    void notShipped_namesNoAddress() {
        Fixture f = paidTwoBrandOrder(null);
        jdbc.update("UPDATE brand_partners SET return_street = 'Lagerweg 2', return_postal_code = '20095', "
                + "return_city = 'Hamburg'");

        submit("203.0.113.32", f.orderId(), List.of(f.a1()));

        assertThat(bodyOfSubjectStartingWith("Eingangsbestätigung"))
                .contains("Noch nicht versendet, wir fragen bei der Marke nach.")
                .doesNotContain("Lagerweg", "Rücksendeadresse");
    }

    @Test
    void deliveredItem_getsWithdrawalReturn() {
        ReturnFixture f = deliveredOrder(null);
        ResponseEntity<Map> r = submit("203.0.113.2", f.orderId(), List.of(f.a1()));

        assertThat(r.getStatusCode().value()).isEqualTo(201);
        List<String> numbers = (List<String>) r.getBody().get("returnNumbers");
        assertThat(numbers).hasSize(1);
        Map<String, Object> row = returnRow(numbers.get(0));
        assertThat(row.get("status")).isEqualTo("REQUESTED");
        assertThat(row.get("reason")).isEqualTo("WITHDRAWAL");
    }

    @Test
    void secondWithdrawalOfSameItem_is409AlreadyWithdrawn() {
        ReturnFixture f = deliveredOrder(null);
        assertThat(submit("203.0.113.3", f.orderId(), List.of(f.a2())).getStatusCode().value()).isEqualTo(201);
        ResponseEntity<Map> again = submit("203.0.113.3", f.orderId(), List.of(f.a2()));

        assertThat(again.getStatusCode().value()).isEqualTo(409);
        Map item = ((List<Map>) again.getBody().get("items")).get(0);
        assertThat(((Number) item.get("itemId")).longValue()).isEqualTo(f.a2());
        assertThat(item.get("reasonNotWithdrawable")).isEqualTo("ALREADY_WITHDRAWN");
        assertThat(declarations(f.orderId())).isEqualTo(1);
    }

    @Test
    void deadlinePassed_is409() {
        ReturnFixture f = deliveredOrder(null);
        jdbc.update("UPDATE orders SET delivered_at = now() - interval '30 days' WHERE id = ?", f.orderId());
        ResponseEntity<Map> r = submit("203.0.113.4", f.orderId(), List.of(f.a1()));

        assertThat(r.getStatusCode().value()).isEqualTo(409);
        assertThat(((List<Map>) r.getBody().get("items")).get(0).get("reasonNotWithdrawable"))
                .isEqualTo("DEADLINE_PASSED");
        assertThat(declarations(f.orderId())).isZero();
    }

    @Test
    void itemNotOnOrder_is400() {
        Fixture f = paidTwoBrandOrder(null);
        assertThat(submit("203.0.113.5", f.orderId(), List.of(999_999L)).getStatusCode().value()).isEqualTo(400);
        assertThat(declarations(f.orderId())).isZero();
    }

    @Test
    void shippedNotDeliveredItem_isRecordedOnly() {
        Fixture f = paidTwoBrandOrder(null);
        assertThat(ship(f.brandBToken(), f.orderId()).getStatusCode().value()).isEqualTo(200);
        ResponseEntity<Map> r = submit("203.0.113.7", f.orderId(), List.of(f.b1()));

        assertThat(r.getStatusCode().value()).isEqualTo(201);
        assertThat((List) r.getBody().get("returnNumbers")).isEmpty();
        assertThat(jdbc.queryForObject("SELECT count(*) FROM returns WHERE order_id = ?", Integer.class,
                f.orderId())).isZero();
        assertThat(jdbc.queryForObject("SELECT count(*) FROM withdrawal_declaration_item WHERE order_item_id = ?",
                Integer.class, f.b1())).isEqualTo(1);
        assertThat(bodyOfSubjectStartingWith("Widerruf eingegangen")).contains("Retoure nach Zustellung anlegen");
    }

    @Test
    void mixedOrder_bothBrandsRecordedOnly_oneDeclaration() {
        Fixture f = paidTwoBrandOrder(null);
        assertThat(ship(f.brandBToken(), f.orderId()).getStatusCode().value()).isEqualTo(200);
        ResponseEntity<Map> r = submit("203.0.113.8", f.orderId(), List.of(f.a1(), f.b1()));

        assertThat(r.getStatusCode().value()).isEqualTo(201);
        assertThat(cancelled(f.a1())).isFalse();
        assertThat((List) r.getBody().get("returnNumbers")).isEmpty(); // return path needs DELIVERED
        assertThat(declarations(f.orderId())).isEqualTo(1);
    }

    private ResponseEntity<Map> adminRefund(String adminToken, Object declarationId, Long... itemIds) {
        return rest.exchange("/admin/withdrawals/" + declarationId + "/refund", HttpMethod.POST,
                new HttpEntity<>(Map.of("itemIds", List.of(itemIds), "withoutBrandAnswer", true), auth(adminToken)), Map.class);
    }

    @Test
    void adminRefund_refundsNotShippedItemsOfEveryBrand_inOneClick() {
        Fixture f = paidTwoBrandOrder(null);
        Object id = submit("203.0.113.20", f.orderId(), List.of(f.a1(), f.b1())).getBody().get("declarationId");
        Map listed = (Map) ((List) rest.exchange("/admin/withdrawals", HttpMethod.GET,
                new HttpEntity<>(null, auth(f.adminToken())), Map.class).getBody().get("content")).get(0);
        assertThat(listed.get("refundOpen")).isEqualTo(true);
        assertThat((List) listed.get("items")).hasSize(2);

        ResponseEntity<Map> r = adminRefund(f.adminToken(), id, f.a1(), f.b1());

        assertThat(r.getStatusCode().value()).isEqualTo(200);
        assertThat(cancelled(f.a1())).isTrue();
        assertThat(cancelled(f.b1())).isTrue();
        verify(paymentProvider, times(2)).refundPayment(any()); // one refund per brand
        assertThat(r.getBody().get("refundOpen")).isEqualTo(false);
        assertThat(adminRefund(f.adminToken(), id, f.a1(), f.b1()).getStatusCode().value()).isEqualTo(409); // nothing left
    }

    @Test
    void adminRefund_skipsItemsTheBrandMarkedShippedMeanwhile() {
        Fixture f = paidTwoBrandOrder(null);
        Object id = submit("203.0.113.21", f.orderId(), List.of(f.b1())).getBody().get("declarationId");
        assertThat(rest.exchange("/brand/orders/" + f.orderId() + "/ship", HttpMethod.POST, new HttpEntity<>(
                Map.of("carrier", "DHL", "trackingNumber", "T-1", "withdrawnItemsShipped", true),
                auth(f.brandBToken())), Map.class).getStatusCode().value()).isEqualTo(200);

        assertThat(adminRefund(f.adminToken(), id, f.b1()).getStatusCode().value()).isEqualTo(409);
        assertThat(cancelled(f.b1())).isFalse();
        verify(paymentProvider, never()).refundPayment(any());
    }

    @Test
    void adminRefund_asCustomer_is403() {
        Fixture f = paidTwoBrandOrder(null);
        Object id = submit("203.0.113.22", f.orderId(), List.of(f.a1())).getBody().get("declarationId");
        assertThat(adminRefund(f.customerToken(), id, f.a1()).getStatusCode().value()).isEqualTo(403);
    }

    @Test
    void sixthSubmitFromSameIp_is429() {
        for (int i = 0; i < 5; i++) {
            HttpHeaders h = new HttpHeaders();
            h.set("X-Forwarded-For", "203.0.113.9");
            assertThat(rest.exchange("/public/withdrawals", HttpMethod.POST, new HttpEntity<>(
                    Map.of("orderNumber", "NOPE-1", "email", "a@b.de", "itemIds", List.of(1)), h), Map.class)
                    .getStatusCode().value()).isEqualTo(404);
        }
        HttpHeaders h = new HttpHeaders();
        h.set("X-Forwarded-For", "203.0.113.9");
        assertThat(rest.exchange("/public/withdrawals", HttpMethod.POST, new HttpEntity<>(
                Map.of("orderNumber", "NOPE-1", "email", "a@b.de", "itemIds", List.of(1)), h), Map.class)
                .getStatusCode().value()).isEqualTo(429);
    }

    @Test
    void adminList_isNewestFirst() {
        Fixture f = paidTwoBrandOrder(null);
        jdbc.update("INSERT INTO withdrawal_declaration(order_id, email, received_at, ip_hash) "
                + "VALUES (?, 'customer@it.local', now() - interval '2 days', 'x')", f.orderId());
        jdbc.update("INSERT INTO withdrawal_declaration(order_id, email, received_at, ip_hash, note) "
                + "VALUES (?, 'customer@it.local', now(), 'x', 'neu')", f.orderId());
        ResponseEntity<Map> r = rest.exchange("/admin/withdrawals", HttpMethod.GET,
                new HttpEntity<>(null, auth(f.adminToken())), Map.class);

        assertThat(r.getStatusCode().value()).isEqualTo(200);
        List<Map> content = (List<Map>) r.getBody().get("content");
        assertThat(content).hasSize(2);
        assertThat(content.get(0).get("note")).isEqualTo("neu");
        assertThat(content.get(0).get("orderNumber")).isEqualTo(numberOf(f.orderId()));
        assertThat(content.get(0).get("email")).isEqualTo("customer@it.local");
    }

    @Test
    void emptyItemIds_is400() {
        Fixture f = paidTwoBrandOrder(null);
        assertThat(submit("203.0.113.10", f.orderId(), List.of()).getStatusCode().value()).isEqualTo(400);
    }

    @Test
    void noteOver1000Chars_is400() {
        Fixture f = paidTwoBrandOrder(null);
        HttpHeaders h = new HttpHeaders();
        h.set("X-Forwarded-For", "203.0.113.11");
        h.setContentType(MediaType.APPLICATION_JSON);
        ResponseEntity<Map> r = rest.exchange("/public/withdrawals", HttpMethod.POST, new HttpEntity<>(
                Map.of("orderNumber", numberOf(f.orderId()), "email", "customer@it.local",
                        "itemIds", List.of(f.a1()), "note", "x".repeat(1001)), h), Map.class);
        assertThat(r.getStatusCode().value()).isEqualTo(400);
        assertThat(declarations(f.orderId())).isZero();
    }

    @Test
    void adminList_asCustomer_is403() {
        Fixture f = paidTwoBrandOrder(null);
        assertThat(rest.exchange("/admin/withdrawals", HttpMethod.GET,
                new HttpEntity<>(null, auth(f.customerToken())), Map.class).getStatusCode().value()).isEqualTo(403);
    }

    @Test
    void withdrawalReceiptListsOnlyTheReturnItCreated_notAnEarlierPartialReturnOfSameItem() {
        ReturnFixture f = deliveredOrder(null); // a1 has quantity 2
        assertThat(requestReturn(f.customerToken(), f.orderId(), f.a1(), 1).getStatusCode().value()).isEqualTo(200);
        String earlier = returnNumberOf(f.orderId(), f.brandAId());
        jdbc.update("UPDATE returns SET status = 'REFUNDED' WHERE return_number = ?", earlier); // no longer mergeable

        ResponseEntity<Map> r = submit("203.0.113.12", f.orderId(), List.of(f.a1()));

        assertThat(r.getStatusCode().value()).isEqualTo(201);
        List<String> numbers = (List<String>) r.getBody().get("returnNumbers");
        assertThat(numbers).hasSize(1).doesNotContain(earlier);
        assertThat(returnRow(numbers.get(0)).get("reason")).isEqualTo("WITHDRAWAL");
    }

}
