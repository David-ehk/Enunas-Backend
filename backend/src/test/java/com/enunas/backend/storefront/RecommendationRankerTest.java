package com.enunas.backend.storefront;

import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;
import java.util.stream.LongStream;

import static com.enunas.backend.storefront.Segment.*;
import static org.assertj.core.api.Assertions.assertThat;

class RecommendationRankerTest {

    private static List<Long> range(long from, long to) {
        return LongStream.rangeClosed(from, to).boxed().toList();
    }

    @Test
    void anonymous_takesFirstNonEmptyPoolInPriorityOrder() {
        var r = RecommendationRanker.rank(
                Map.of(STAR, List.of(), STREETWEAR, List.of(1L, 2L), CULTURAL, List.of(3L)),
                Map.of(), List.of(), 2);
        assertThat(r.productIds()).containsExactly(1L, 2L);
        assertThat(r.primarySegment()).isEqualTo(STREETWEAR);
    }

    @Test
    void anonymous_backfillsFromLaterPoolsThenNewest() {
        var r = RecommendationRanker.rank(
                Map.of(STREETWEAR, List.of(1L), CULTURAL, List.of(2L)),
                Map.of(), List.of(9L, 1L, 8L), 4);
        assertThat(r.productIds()).containsExactly(1L, 2L, 9L, 8L);
    }

    @Test
    void personalized_largestRemainderAndInterleave() {
        var r = RecommendationRanker.rank(
                Map.of(STREETWEAR, range(1, 10), CULTURAL, range(11, 20), ATHLEISURE, range(21, 30)),
                Map.of(STREETWEAR, 0.6, CULTURAL, 0.3, ATHLEISURE, 0.1),
                List.of(), 8);
        assertThat(r.productIds()).containsExactly(1L, 11L, 21L, 2L, 12L, 3L, 4L, 5L);
        assertThat(r.primarySegment()).isEqualTo(STREETWEAR);
    }

    @Test
    void personalized_topSegmentGetsAtLeastOneSlot() {
        var r = RecommendationRanker.rank(
                Map.of(STREETWEAR, range(1, 5), CULTURAL, range(11, 15)),
                Map.of(STREETWEAR, 0.05, CULTURAL, 0.95), List.of(), 1);
        assertThat(r.productIds()).containsExactly(11L);
    }

    @Test
    void personalized_keepsAdminOrderWithinSegment() {
        var r = RecommendationRanker.rank(
                Map.of(STREETWEAR, List.of(5L, 3L, 9L)),
                Map.of(STREETWEAR, 1.0), List.of(), 3);
        assertThat(r.productIds()).containsExactly(5L, 3L, 9L);
    }

    @Test
    void personalized_shortPoolBackfillsByScoreThenPriorityThenNewest() {
        var r = RecommendationRanker.rank(
                Map.of(STREETWEAR, List.of(1L), CULTURAL, List.of(), STAR, List.of(7L)),
                Map.of(STREETWEAR, 0.7, CULTURAL, 0.3), List.of(8L, 9L), 4);
        assertThat(r.productIds()).containsExactly(1L, 7L, 8L, 9L);
    }

    @Test
    void dedupesAcrossPoolsAndNewest() {
        var r = RecommendationRanker.rank(
                Map.of(STREETWEAR, List.of(1L), CULTURAL, List.of(1L)),
                Map.of(STREETWEAR, 0.5, CULTURAL, 0.5), List.of(1L), 3);
        assertThat(r.productIds()).containsExactly(1L);
    }

    @Test
    void emptyEverything_returnsNewest() {
        var r = RecommendationRanker.rank(Map.of(), Map.of(), List.of(9L, 8L), 2);
        assertThat(r.productIds()).containsExactly(9L, 8L);
        assertThat(r.primarySegment()).isNull();
    }

    @Test
    void personalized_remainderTie_goesToFixedSegmentOrder_notHigherScore() {
        // size 2: streetwear 0.5 slots, cultural 1.5 -> equal remainders; the spare slot goes to streetwear
        var r = RecommendationRanker.rank(
                Map.of(STREETWEAR, range(1, 5), CULTURAL, range(11, 15)),
                Map.of(STREETWEAR, 0.25, CULTURAL, 0.75), List.of(), 2);
        assertThat(r.productIds()).containsExactly(11L, 1L);
    }

    @Test
    void equalScores_primaryFollowsFixedSegmentOrder() {
        var r = RecommendationRanker.rank(Map.of(), Map.of(ATHLEISURE, 0.5, STREETWEAR, 0.5), List.of(), 2);
        assertThat(r.primarySegment()).isEqualTo(STREETWEAR);
    }
}
