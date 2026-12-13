package com.enunas.backend.product.productlisting;

import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

/** PAngV §11: a reduction is measured against the lowest price of the 30 days before it began. */
class PriceReferenceTest {

    private static final LocalDateTime NOW = LocalDateTime.of(2026, 12, 12, 12, 0);

    private static PriceReference.Point regular(String price, int daysAgo) {
        return new PriceReference.Point(new BigDecimal(price), false, NOW.minusDays(daysAgo));
    }

    private static PriceReference.Point sale(String price, int daysAgo) {
        return new PriceReference.Point(new BigDecimal(price), true, NOW.minusDays(daysAgo));
    }

    private static BigDecimal reference(String newPrice, boolean onSale, String current,
                                        PriceReference.Point... history) {
        return PriceReference.of(new BigDecimal(newPrice), onSale,
                current == null ? null : new BigDecimal(current), List.of(history), NOW);
    }

    @Test
    void noReferenceWithoutASale() {
        assertThat(reference("90", false, "100", regular("100", 40))).isNull();
    }

    @Test
    void newSaleIsMeasuredAgainstTheLowestPriceOfTheLast30Days() {
        assertThat(reference("90", true, null, regular("100", 40), sale("80", 20), regular("100", 10)))
                .isEqualByComparingTo("80");
    }

    @Test
    void thePriceAlreadyInForceWhenTheWindowOpensCounts() {
        assertThat(reference("70", true, null, regular("100", 90))).isEqualByComparingTo("100");
    }

    @Test
    void pricesThatEndedBeforeTheWindowDoNotCount() {
        assertThat(reference("70", true, null, regular("50", 90), regular("100", 60)))
                .isEqualByComparingTo("100");
    }

    @Test
    void aDeeperCutDuringTheSameSaleKeepsTheReference() {
        assertThat(reference("60", true, "100", regular("100", 50), sale("80", 40)))
                .isEqualByComparingTo("100");
    }

    @Test
    void raisingTheSalePriceStartsANewReduction() {
        assertThat(reference("90", true, "100", regular("100", 20), sale("70", 10)))
                .isEqualByComparingTo("70");
    }

    @Test
    void noKnownPriorPriceMeansNoReference() {
        assertThat(reference("70", true, null)).isNull();
    }
}
