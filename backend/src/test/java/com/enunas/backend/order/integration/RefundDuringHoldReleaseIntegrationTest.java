package com.enunas.backend.order.integration;

import com.enunas.backend.brandpartner.brandeconomics.BrandEconomics;
import com.enunas.backend.ledger.ReconciliationService;
import com.enunas.backend.payment.PaymentProvider;
import com.enunas.backend.user.EmailService;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.HttpEntity;
import org.springframework.http.HttpMethod;
import org.springframework.http.ResponseEntity;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean;

import java.math.BigDecimal;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

/** ISS-0040: money refunded during the payout hold must never be released to the brand. */
@SuppressWarnings("rawtypes")
class RefundDuringHoldReleaseIntegrationTest extends AbstractItemCancellationIntegrationTest {

    @MockitoBean EmailService emailService;
    @MockitoSpyBean PaymentProvider paymentProvider;
    @Autowired ReconciliationService reconciliationService;

    private BrandEconomics eco(long brandId) {
        return brandEconomicsRepository.findByBrandPartner_Id(brandId).orElseThrow();
    }

    /** What the ledger says the brand is owed for this order: originals plus their reversals. */
    private BigDecimal ledgerNet(long orderId, long brandId) {
        return jdbc.queryForObject(
                "SELECT COALESCE(SUM(brand_payout), 0) FROM ledger_entries WHERE order_id = ? AND brand_partner_id = ?",
                BigDecimal.class, orderId, brandId);
    }

    @Test
    void brandFullyCancelledDuringHold_releaseCreditsNothing() {
        Fixture f = paidTwoBrandOrder(null);
        assertThat(cancelItems(f.adminToken(), f.orderId(), List.of(f.b1())).getStatusCode().value()).isEqualTo(200);

        releaseAllPending(f.orderId());

        BrandEconomics b = eco(f.brandBId());
        assertThat(b.getPayoutBalance()).isEqualByComparingTo("0");
        assertThat(b.getPendingBalance()).isEqualByComparingTo("0");
        assertThat(b.getOutstandingDebt()).isEqualByComparingTo("0");
        assertThat(reconciliationService.checkBrand(f.brandBId()).clean()).isTrue();
    }

    @Test
    void oneItemCancelledDuringHold_releaseCreditsOnlyWhatIsLeft() {
        Fixture f = paidTwoBrandOrder(null);
        assertThat(cancelItems(f.adminToken(), f.orderId(), List.of(f.a1())).getStatusCode().value()).isEqualTo(200);
        BigDecimal owed = ledgerNet(f.orderId(), f.brandAId());

        releaseAllPending(f.orderId());

        BrandEconomics a = eco(f.brandAId());
        assertThat(owed).isPositive();
        assertThat(a.getPayoutBalance()).isEqualByComparingTo(owed);
        assertThat(a.getPendingBalance()).isEqualByComparingTo("0");
        assertThat(reconciliationService.checkBrand(f.brandAId()).clean()).isTrue();
    }

    @Test
    void cancelledAfterRelease_debitsTheReleasedBalance() {
        Fixture f = paidTwoBrandOrder(null);
        releaseAllPending(f.orderId());
        assertThat(cancelItems(f.adminToken(), f.orderId(), List.of(f.a1())).getStatusCode().value()).isEqualTo(200);

        releaseAllPending(f.orderId()); // a second nightly run must not touch it again

        BrandEconomics a = eco(f.brandAId());
        assertThat(a.getPayoutBalance()).isEqualByComparingTo(ledgerNet(f.orderId(), f.brandAId()));
        assertThat(a.getPendingBalance()).isEqualByComparingTo("0");
        assertThat(reconciliationService.checkBrand(f.brandAId()).clean()).isTrue();
    }

    @Test
    void wholeOrderCancelledDuringHold_releaseCreditsNothing() {
        Fixture f = paidTwoBrandOrder(null);
        assertThat(cancel(f.adminToken(), f.orderId()).getStatusCode().is2xxSuccessful()).isTrue();

        releaseAllPending(f.orderId());

        for (long brand : List.of(f.brandAId(), f.brandBId())) {
            assertThat(eco(brand).getPayoutBalance()).isEqualByComparingTo("0");
            assertThat(eco(brand).getPendingBalance()).isEqualByComparingTo("0");
            assertThat(reconciliationService.checkBrand(brand).clean()).isTrue();
        }
    }

    @Test
    void refundAfterRelease_leavesOtherOrdersHeldMoneyAlone() {
        Fixture f = paidTwoBrandOrder(null);
        releaseAllPending(f.orderId());
        long order2 = secondPaidOrderForBrandA(f);
        BigDecimal held2 = ledgerNet(order2, f.brandAId());
        assertThat(cancelItems(f.adminToken(), f.orderId(), List.of(f.a1())).getStatusCode().value()).isEqualTo(200);

        assertThat(eco(f.brandAId()).getPendingBalance()).isEqualByComparingTo(held2);
        releaseAllPending(order2);
        assertThat(eco(f.brandAId()).getPayoutBalance())
                .isEqualByComparingTo(ledgerNet(f.orderId(), f.brandAId()).add(held2));
        assertThat(reconciliationService.checkBrand(f.brandAId()).clean()).isTrue();
    }

    private long secondPaidOrderForBrandA(Fixture f) {
        long listingId = jdbc.queryForObject(
                "SELECT listing_id_snapshot FROM order_items WHERE id = ?", Long.class, f.a2());
        long oid = orderId(postOrder(login("customer@it.local", "Customer123!"), null, List.of(item(listingId, 1))));
        confirmPaid(oid);
        return oid;
    }

    private ResponseEntity<Map> cancel(String adminToken, long oid) {
        return rest.exchange("/admin/orders/" + oid + "/cancel", HttpMethod.POST,
                new HttpEntity<>(Map.of("reason", "CUSTOMER_REQUEST"), auth(adminToken)), Map.class);
    }
}
