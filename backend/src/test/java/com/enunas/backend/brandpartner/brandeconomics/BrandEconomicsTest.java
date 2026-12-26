package com.enunas.backend.brandpartner.brandeconomics;

import org.junit.jupiter.api.Test;

import java.math.BigDecimal;

import static org.assertj.core.api.Assertions.assertThat;

class BrandEconomicsTest {

    private static BigDecimal d(String v) {
        return new BigDecimal(v);
    }

    private BrandEconomics eco(String pending, String payout, String debt) {
        BrandEconomics eco = BrandEconomics.builder().build();
        eco.resetTo(BigDecimal.ZERO, BigDecimal.ZERO, d(pending), d(payout), d(debt));
        return eco;
    }

    @Test
    void heldDebitTakesPendingThenPayoutThenDebt() {
        BrandEconomics eco = eco("30.00", "20.00", "0");

        BigDecimal newDebt = eco.debit(d("70.00"), true);

        assertThat(eco.getPendingBalance()).isEqualByComparingTo("0");
        assertThat(eco.getPayoutBalance()).isEqualByComparingTo("0");
        assertThat(eco.getOutstandingDebt()).isEqualByComparingTo("20.00");
        assertThat(newDebt).isEqualByComparingTo("20.00");
    }

    @Test
    void debitWithoutHoldLeavesPendingAlone() {
        BrandEconomics eco = eco("30.00", "20.00", "0");

        eco.debit(d("25.00"), false);

        assertThat(eco.getPendingBalance()).isEqualByComparingTo("30.00");
        assertThat(eco.getPayoutBalance()).isEqualByComparingTo("0");
        assertThat(eco.getOutstandingDebt()).isEqualByComparingTo("5.00");
    }

    @Test
    void releaseAbsorbsDebtFirstAndClipsPendingAtZero() {
        BrandEconomics eco = eco("10.00", "0", "4.00");

        BigDecimal absorbed = eco.releaseHeld(d("12.00"));

        assertThat(absorbed).isEqualByComparingTo("4.00");
        assertThat(eco.getOutstandingDebt()).isEqualByComparingTo("0");
        assertThat(eco.getPayoutBalance()).isEqualByComparingTo("8.00");
        assertThat(eco.getPendingBalance()).isEqualByComparingTo("0");
    }

    @Test
    void transferPaysOutAndSettlesDebtWithoutGoingBelowZero() {
        BrandEconomics eco = eco("0", "50.00", "10.00");

        eco.recordTransfer(d("40.00"), d("10.00"));

        assertThat(eco.getPayoutBalance()).isEqualByComparingTo("0");
        assertThat(eco.getPaidOutTotal()).isEqualByComparingTo("40.00");
        assertThat(eco.getOutstandingDebt()).isEqualByComparingTo("0");
    }

    @Test
    void transferAboveTheBalanceBecomesDebt() {
        BrandEconomics eco = eco("0", "20.00", "10.00");

        eco.recordTransfer(d("40.00"), d("10.00"));

        assertThat(eco.getPayoutBalance()).isEqualByComparingTo("0");
        assertThat(eco.getOutstandingDebt()).isEqualByComparingTo("30.00");
    }

    @Test
    void transferWhoseDebtIsAlreadyGoneLeavesThatPartOnTheBalance() {
        BrandEconomics eco = eco("20.00", "50.00", "10.00");
        eco.releaseHeld(d("20.00"));

        eco.recordTransfer(d("40.00"), d("10.00"));

        assertThat(eco.getPayoutBalance()).isEqualByComparingTo("20.00");
        assertThat(eco.getOutstandingDebt()).isEqualByComparingTo("0");
    }

    @Test
    void firstOfTwoTransfersLeavesTheShareOfTheSecond() {
        BrandEconomics eco = eco("0", "50.00", "10.00");

        eco.recordTransfer(d("35.00"), d("8.75"));

        assertThat(eco.getPayoutBalance()).isEqualByComparingTo("6.25");
        assertThat(eco.getOutstandingDebt()).isEqualByComparingTo("1.25");
    }
}
