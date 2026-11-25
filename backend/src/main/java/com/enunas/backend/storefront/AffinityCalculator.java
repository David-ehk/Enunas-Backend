package com.enunas.backend.storefront;

import java.time.Duration;
import java.time.LocalDateTime;
import java.util.Comparator;
import java.util.EnumMap;
import java.util.List;
import java.util.Map;

final class AffinityCalculator {

    private AffinityCalculator() {
    }

    /** Share of the customer's taste per segment, summing to 1. Empty means no usable history. */
    static Map<Segment, Double> computeAffinity(List<QualifyingLine> lines, LocalDateTime now, RecommendationProperties cfg) {
        List<QualifyingLine> scored = lines.stream().filter(l -> !l.segments().isEmpty()).toList();
        if (scored.isEmpty()) {
            return Map.of();
        }
        Map<Segment, Double> raw = new EnumMap<>(Segment.class);
        for (QualifyingLine l : scored) {
            double days = Duration.between(l.paidAt(), now).toSeconds() / 86400.0;
            double w = l.amount().doubleValue() * Math.pow(0.5, days / cfg.halfLifeDays());
            l.segments().forEach(s -> raw.merge(s, w / l.segments().size(), Double::sum));
        }
        double bonus = cfg.lastPurchaseBonus() * raw.values().stream().mapToDouble(Double::doubleValue).max().orElse(0);
        // Lines of one order share paidAt and arrive unsorted, so all of them share the bonus, by value.
        LocalDateTime latestPaidAt = scored.stream().map(QualifyingLine::paidAt).max(Comparator.naturalOrder()).orElseThrow();
        List<QualifyingLine> latest = scored.stream().filter(l -> l.paidAt().equals(latestPaidAt)).toList();
        double latestTotal = latest.stream().mapToDouble(l -> l.amount().doubleValue()).sum();
        for (QualifyingLine l : latest) {
            double share = latestTotal > 0 ? l.amount().doubleValue() / latestTotal : 1.0 / latest.size();
            l.segments().forEach(s -> raw.merge(s, bonus * share / l.segments().size(), Double::sum));
        }

        double total = raw.values().stream().mapToDouble(Double::doubleValue).sum();
        if (!(total > 0)) {
            return Map.of(); // zero-amount lines carry no signal
        }
        Map<Segment, Double> scores = new EnumMap<>(Segment.class);
        raw.forEach((s, v) -> scores.put(s, v / total));
        return scores;
    }
}
