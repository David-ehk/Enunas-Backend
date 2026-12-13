package com.enunas.backend.order.integration;

import com.enunas.backend.ledger.ReconciliationService;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;

import java.math.BigDecimal;

import static org.assertj.core.api.Assertions.assertThat;

/** ISS-0040: a return refund released inside the payout hold must not be released to the brand. */
class ReturnRefundDuringHoldIntegrationTest extends AbstractReturnRefundIntegrationTest {

    @Autowired ReconciliationService reconciliationService;

    @Test
    void returnRefundedDuringHold_releaseCreditsOnlyTheRest() {
        ReturnFixture f = deliveredOrder(null);
        String rn = receivedReturn(f, f.a1(), 1);
        assertThat(releaseRefund(f.adminToken(), rn, null).getStatusCode().value()).isEqualTo(200);
        BigDecimal owed = jdbc.queryForObject(
                "SELECT COALESCE(SUM(brand_payout), 0) FROM ledger_entries WHERE order_id = ? AND brand_partner_id = ?",
                BigDecimal.class, f.orderId(), f.brandAId());

        releaseAllPending(f.orderId());

        var eco = brandEconomicsRepository.findByBrandPartner_Id(f.brandAId()).orElseThrow();
        assertThat(eco.getPayoutBalance()).isEqualByComparingTo(owed);
        assertThat(eco.getPendingBalance()).isEqualByComparingTo("0");
        assertThat(reconciliationService.checkBrand(f.brandAId()).clean()).isTrue();
    }
}
