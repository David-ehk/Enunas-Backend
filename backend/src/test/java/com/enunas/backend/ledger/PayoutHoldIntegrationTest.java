package com.enunas.backend.ledger;

import com.enunas.backend.brandpartner.brandeconomics.BrandEconomics;
import com.enunas.backend.discount.integration.AbstractDiscountIntegrationTest;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

/** The payout hold with the configured value: 30 days from the payment (ISS-0008). */
class PayoutHoldIntegrationTest extends AbstractDiscountIntegrationTest {

    @Test
    void nothingIsReleasedOnDay29_everythingOnDay30() {
        seedCustomer();
        BrandFixture brand = seedBrand("BrandA", "brand-a", "0.18");
        long listing = seedListing(brand.brand(), brand.user(), "50.00", 5);
        long order = orderId(postOrder(login("customer@it.local", "Customer123!"), null, List.of(item(listing, 1))));
        confirmPaid(order);
        BigDecimal earned = economics(brand).getPendingBalance();
        assertThat(earned).isGreaterThanOrEqualTo(new BigDecimal("41.00"));

        daysPass(29);
        assertThat(economics(brand).getPayoutBalance()).isEqualByComparingTo("0.00");
        assertThat(economics(brand).getPendingBalance()).isEqualByComparingTo(earned);

        daysPass(1);
        assertThat(economics(brand).getPayoutBalance()).isEqualByComparingTo(earned);
        assertThat(economics(brand).getPendingBalance()).isEqualByComparingTo("0.00");
    }

    /** Moves the release date towards today, then runs the nightly release. */
    private void daysPass(int days) {
        updateLedger("UPDATE ledger_entries SET payout_eligible_at = payout_eligible_at - make_interval(days => ?)", days);
        ledgerService.releasePendingBalances();
    }

    private BrandEconomics economics(BrandFixture brand) {
        return brandEconomicsRepository.findByBrandPartner_Id(brand.brand().getId()).orElseThrow();
    }
}
