package com.enunas.backend.order.integration;

import com.enunas.backend.exception.PaymentRejectedException;
import com.enunas.backend.payment.RefundStatusResult;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpEntity;
import org.springframework.http.HttpMethod;

import java.math.BigDecimal;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doThrow;

@SuppressWarnings({"rawtypes", "unchecked"})
class ReturnPostageRefundIntegrationTest extends AbstractReturnRefundIntegrationTest {

    private static final Map<String, Object> SHIPMENT =
            Map.of("carrier", "DHL", "trackingNumber", "003404341234", "postageCost", 5.49);

    /** Brand A's return (itemId/qty null = whole order) with the customer's 5.49 postage, then approved and received. */
    private String receivedFaultyWithPostage(ReturnFixture f, Long itemId, Integer qty, boolean faulty) {
        assertThat(requestReturn(f.customerToken(), f.orderId(), itemId, qty).getStatusCode().value()).isEqualTo(200);
        String rn = returnNumberOf(f.orderId(), f.brandAId());
        if (faulty) jdbc.update("UPDATE returns SET reason = 'DAMAGED' WHERE return_number = ?", rn);
        assertThat(saveShipment(f.customerToken(), f.orderId(), rn, SHIPMENT).getStatusCode().value()).isEqualTo(200);
        assertThat(approve(f.adminToken(), rn).getStatusCode().value()).isEqualTo(200);
        assertThat(brandReceive(f.brandAToken(), rn).getStatusCode().value()).isEqualTo(200);
        return rn;
    }

    private String faultyWithPostage(ReturnFixture f) {
        return receivedFaultyWithPostage(f, f.a1(), 1, true);
    }

    private Map preview(ReturnFixture f, String rn) {
        return rest.exchange("/admin/returns/" + rn + "/refund-preview", HttpMethod.GET,
                new HttpEntity<>(null, auth(f.adminToken())), Map.class).getBody();
    }

    private static BigDecimal money(Object o) {
        return new BigDecimal(o.toString());
    }

    private BigDecimal goods(Map preview) {
        return money(preview.get("itemsAmount")).add(money(preview.get("shippingAmount")));
    }

    @Test
    void previewShowsClaimedPostageOutsideTotal() {
        ReturnFixture f = deliveredOrder(null);
        String rn = faultyWithPostage(f);
        Map p = preview(f, rn);
        assertThat(money(p.get("postageClaimed"))).isEqualByComparingTo("5.49");
        assertThat(p.get("postageAmount")).isNull();
        assertThat(money(p.get("total"))).isEqualByComparingTo(goods(p));
    }

    @Test
    void releaseWithFlagAddsPostage() {
        ReturnFixture f = deliveredOrder(null);
        String rn = faultyWithPostage(f);
        BigDecimal goods = goods(preview(f, rn));
        assertThat(releaseRefund(f.adminToken(), rn, null, true).getStatusCode().value()).isEqualTo(200);
        assertThat((BigDecimal) returnRow(rn).get("refund_amount")).isEqualByComparingTo(goods.add(new BigDecimal("5.49")));
        assertThat((BigDecimal) returnRow(rn).get("refund_postage_amount")).isEqualByComparingTo("5.49");
        Map p = preview(f, rn);
        assertThat(p.get("stored")).isEqualTo(true);
        assertThat(money(p.get("postageAmount"))).isEqualByComparingTo("5.49");
        assertThat(p.get("postageClaimed")).isNull();
        assertThat(money(p.get("total"))).isEqualByComparingTo((BigDecimal) returnRow(rn).get("refund_amount"));
    }

    @Test
    void ledgerExcludesPostage() {
        ReturnFixture f = deliveredOrder(null);
        String rn = faultyWithPostage(f);
        BigDecimal goods = goods(preview(f, rn));
        releaseRefund(f.adminToken(), rn, null, true);
        BigDecimal ledger = jdbc.queryForObject("SELECT total_amount FROM ledger_entries WHERE external_reference_id = ? "
                + "AND entry_type = 'REFUND_REVERSAL'", BigDecimal.class, returnRow(rn).get("refund_transaction_id"));
        assertThat(ledger.negate()).isEqualByComparingTo(goods);
    }

    @Test
    void releaseWithoutFlagIgnoresClaim() {
        ReturnFixture f = deliveredOrder(null);
        String rn = faultyWithPostage(f);
        BigDecimal goods = goods(preview(f, rn));
        assertThat(releaseRefund(f.adminToken(), rn, null, false).getStatusCode().value()).isEqualTo(200);
        assertThat(returnRow(rn).get("refund_postage_amount")).isNull();
        assertThat((BigDecimal) returnRow(rn).get("refund_amount")).isEqualByComparingTo(goods);
    }

    @Test
    void flagWithoutClaimIsIgnored() {
        ReturnFixture f = deliveredOrder(null);
        String rn = receivedFaultyWithPostage(f, f.a1(), 1, false);   // NO_LONGER_WANTED: no postage stored
        assertThat(releaseRefund(f.adminToken(), rn, null, true).getStatusCode().value()).isEqualTo(200);
        assertThat(returnRow(rn).get("refund_postage_amount")).isNull();
    }

    @Test
    void capExceeded409SendsNothing() {
        ReturnFixture f = deliveredOrder(null);
        String a = receivedFaultyWithPostage(f, null, null, true);   // whole order: brand A and brand B returns
        String b = returnNumberOf(f.orderId(), f.brandBId());
        assertThat(approve(f.adminToken(), b).getStatusCode().value()).isEqualTo(200);
        assertThat(brandReceive(f.brandBToken(), b).getStatusCode().value()).isEqualTo(200);
        assertThat(releaseRefund(f.adminToken(), b, null, false).getStatusCode().value()).isEqualTo(200);
        var resp = releaseRefund(f.adminToken(), a, null, true);
        assertThat(resp.getStatusCode().value()).isEqualTo(409);
        assertThat(resp.getBody().get("message").toString()).contains("Rücksendekosten übersteigen den erstattbaren Betrag");
        assertThat(returnRow(a).get("refund_claim_key")).isNull();
        assertThat(releaseRefund(f.adminToken(), a, null, false).getStatusCode().value()).isEqualTo(200);
    }

    @Test
    void rejectedProviderClearsPostage() {
        ReturnFixture f = deliveredOrder(null);
        String rn = faultyWithPostage(f);
        doThrow(new PaymentRejectedException("nope", null)).when(paymentProvider).refundPayment(any());
        assertThat(releaseRefund(f.adminToken(), rn, null, true).getStatusCode().value()).isEqualTo(400);
        assertThat(returnRow(rn).get("refund_postage_amount")).isNull();
        assertThat(returnRow(rn).get("refund_claim_key")).isNull();
    }

    @Test
    void resendReusesPostage() {
        ReturnFixture f = deliveredOrder(null);
        String rn = faultyWithPostage(f);
        mockPaymentStore.forceNextRefundStatus(RefundStatusResult.Status.PROCESSING);
        assertThat(releaseRefund(f.adminToken(), rn, null, true).getStatusCode().value()).isEqualTo(200);
        BigDecimal amount = (BigDecimal) returnRow(rn).get("refund_amount");
        mockPaymentStore.setRefundStatus((String) returnRow(rn).get("refund_transaction_id"),
                RefundStatusResult.Status.FAILED);
        confirmRefunds(f.orderId());
        assertThat(returnRow(rn).get("refund_state")).isEqualTo("FAILED");
        assertThat(releaseRefund(f.adminToken(), rn, null, false).getStatusCode().value()).isEqualTo(200);
        assertThat((BigDecimal) returnRow(rn).get("refund_amount")).isEqualByComparingTo(amount);
        assertThat((BigDecimal) returnRow(rn).get("refund_postage_amount")).isEqualByComparingTo("5.49");
    }
}
