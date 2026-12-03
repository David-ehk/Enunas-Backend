package com.enunas.backend.business.entry;

import org.junit.jupiter.api.Test;

import java.math.BigDecimal;

import static com.enunas.backend.business.entry.VatTreatment.*;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class VatCalculatorTest {

    private static BigDecimal d(String s) {
        return new BigDecimal(s);
    }

    private static void check(VatResult r, String rate, String vat, String counted) {
        assertThat(r.rate()).isEqualByComparingTo(rate);
        assertThat(r.vatAmount()).isEqualByComparingTo(vat);
        assertThat(r.countedAmount()).isEqualByComparingTo(counted);
        assertThat(r.vatAmount().scale()).isEqualTo(2);
        assertThat(r.countedAmount().scale()).isEqualTo(2);
    }

    @Test
    void germanVatSplitsOutVat() {
        check(VatCalculator.compute(d("119.00"), GERMAN_VAT, d("19"), null), "19", "19.00", "100.00");
    }

    @Test
    void notDeductibleCountsGross() {
        check(VatCalculator.compute(d("119.00"), VAT_NOT_DEDUCTIBLE, d("19"), null), "19", "19.00", "119.00");
    }

    @Test
    void reverseChargeIsInformational() {
        check(VatCalculator.compute(d("100.00"), REVERSE_CHARGE, d("19"), null), "19", "19.00", "100.00");
    }

    @Test
    void noVatForcesRateZero() {
        check(VatCalculator.compute(d("50.00"), NO_VAT, d("19"), null), "0", "0.00", "50.00");
    }

    @Test
    void negativeCredit() {
        check(VatCalculator.compute(d("-119.00"), GERMAN_VAT, d("19"), null), "19", "-19.00", "-100.00");
    }

    @Test
    void overrideReplacesComputedVat() {
        check(VatCalculator.compute(d("119.00"), GERMAN_VAT, d("19"), d("12.00")), "19", "12.00", "107.00");
    }

    @Test
    void roundsHalfUp() {
        check(VatCalculator.compute(d("10.00"), GERMAN_VAT, d("19"), null), "19", "1.60", "8.40");
    }

    @Test
    void zeroOverrideAllowedOnNonzeroAmount() {
        check(VatCalculator.compute(d("119.00"), GERMAN_VAT, d("19"), d("0.00")), "19", "0.00", "119.00");
    }

    @Test
    void overrideWithWrongSignRejected() {
        assertThatThrownBy(() -> VatCalculator.compute(d("119.00"), GERMAN_VAT, d("19"), d("-1.00")))
                .isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void overrideOnNegativeAmountWithPositiveRejected() {
        assertThatThrownBy(() -> VatCalculator.compute(d("-119.00"), GERMAN_VAT, d("19"), d("1.00")))
                .isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void overrideLargerThanAmountRejected() {
        assertThatThrownBy(() -> VatCalculator.compute(d("119.00"), GERMAN_VAT, d("19"), d("120.00")))
                .isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void nonzeroOverrideOnZeroAmountRejected() {
        assertThatThrownBy(() -> VatCalculator.compute(d("0.00"), GERMAN_VAT, d("19"), d("1.00")))
                .isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void overrideOnNoVatRejected() {
        assertThatThrownBy(() -> VatCalculator.compute(d("50.00"), NO_VAT, d("0"), d("1.00")))
                .isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void overrideOnReverseChargeRejected() {
        assertThatThrownBy(() -> VatCalculator.compute(d("100.00"), REVERSE_CHARGE, d("19"), d("1.00")))
                .isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void rateOutOfRangeRejected() {
        assertThatThrownBy(() -> VatCalculator.compute(d("100.00"), GERMAN_VAT, d("101"), null))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> VatCalculator.compute(d("100.00"), GERMAN_VAT, d("-1"), null))
                .isInstanceOf(IllegalArgumentException.class);
    }
}
