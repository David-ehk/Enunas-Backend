package com.enunas.backend.storefront;

import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Map;
import java.util.Set;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.within;

class AffinityCalculatorTest {

    private static final RecommendationProperties CFG = new RecommendationProperties(90, 0.5);
    private static final LocalDateTime NOW = LocalDateTime.of(2026, 11, 23, 12, 0);

    private static QualifyingLine line(int euro, LocalDateTime paidAt, Segment... segs) {
        return new QualifyingLine(1L, Set.of(segs), BigDecimal.valueOf(euro), paidAt);
    }

    /** The primary segment as callers observe it: through the ranking. */
    private static Segment primary(Map<Segment, Double> scores) {
        return RecommendationRanker.rank(Map.of(), scores, List.of(), 1).primarySegment();
    }

    private static Map<Segment, Double> calc(QualifyingLine... lines) {
        return AffinityCalculator.computeAffinity(List.of(lines), NOW, CFG);
    }

    @Test
    void singlePurchase_givesAllWeightToItsSegment() {
        var a = calc(line(100, NOW, Segment.STREETWEAR));
        assertThat(a).containsOnlyKeys(Segment.STREETWEAR);
        assertThat(a.get(Segment.STREETWEAR)).isCloseTo(1.0, within(1e-9));
        assertThat(primary(a)).isEqualTo(Segment.STREETWEAR);
    }

    @Test
    void multiCategoryProduct_splitsEqually() {
        var a = calc(line(100, NOW, Segment.STREETWEAR, Segment.CULTURAL));
        assertThat(a.get(Segment.STREETWEAR)).isCloseTo(0.5, within(1e-9));
        assertThat(a.get(Segment.CULTURAL)).isCloseTo(0.5, within(1e-9));
    }

    @Test
    void olderPurchaseDecays() {
        var a = calc(line(100, NOW.minusDays(90), Segment.STREETWEAR), line(100, NOW, Segment.CULTURAL));
        assertThat(a.get(Segment.CULTURAL)).isCloseTo(0.75, within(1e-9));
        assertThat(primary(a)).isEqualTo(Segment.CULTURAL);
    }

    @Test
    void lastPurchaseBonus_flipsPrimary() {
        var a = calc(line(100, NOW.minusDays(10), Segment.STREETWEAR), line(60, NOW, Segment.CULTURAL));
        assertThat(primary(a)).isEqualTo(Segment.CULTURAL);
    }

    @Test
    void noSegmentLines_areNoHistory() {
        assertThat(calc(line(100, NOW)).isEmpty()).isTrue();
        assertThat(AffinityCalculator.computeAffinity(List.of(), NOW, CFG).isEmpty()).isTrue();
    }

    @Test
    void tieBreak_usesPriorityOrder() {
        var a = calc(line(100, NOW, Segment.ATHLEISURE, Segment.STREETWEAR));
        assertThat(primary(a)).isEqualTo(Segment.STREETWEAR);
    }

    @Test
    void Segment_jsonKeyIsLowercase() {
        assertThat(Segment.STREETWEAR.key()).isEqualTo("streetwear");
        assertThat(Segment.fromKey("star")).contains(Segment.STAR);
        assertThat(Segment.fromKey("x")).isEmpty();
    }

    @Test
    void linesPaidAtTheSameMoment_shareBonusByValue_whateverTheirOrder() {
        var small = line(100, NOW, Segment.STREETWEAR);
        var big = line(300, NOW, Segment.CULTURAL);
        assertThat(calc(small, big).get(Segment.STREETWEAR)).isCloseTo(0.25, within(1e-9));
        assertThat(calc(big, small).get(Segment.STREETWEAR)).isCloseTo(0.25, within(1e-9));
    }

    @Test
    void zeroAmountLatestPurchase_stillReceivesBonus() {
        var a = calc(line(100, NOW.minusDays(90), Segment.STREETWEAR), line(0, NOW, Segment.CULTURAL));
        // streetwear 50 after one half-life, bonus 25 to the free latest line
        assertThat(a.get(Segment.CULTURAL)).isCloseTo(1.0 / 3, within(1e-9));
    }
}
