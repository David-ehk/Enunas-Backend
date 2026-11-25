package com.enunas.backend.storefront;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.EnumMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/** Orders a recommendation rail. Inputs are already filtered and in admin/newest order; this only slots, interleaves, dedupes and backfills. */
public final class RecommendationRanker {

    public record Ranking(List<Long> productIds, Segment primarySegment) {}

    private RecommendationRanker() {}

    public static Ranking rank(Map<Segment, List<Long>> pools, Map<Segment, Double> affinity, List<Long> newest, int size) {
        Set<Long> out = new LinkedHashSet<>();
        Segment primary = null;

        // Segments with score > 0, highest first; ties keep SCORED order (sort is stable).
        List<Segment> scored = Segment.SCORED.stream()
                .filter(s -> affinity.getOrDefault(s, 0.0) > 0)
                .sorted(Comparator.comparing((Segment s) -> affinity.get(s)).reversed())
                .toList();

        if (!scored.isEmpty()) {
            primary = scored.get(0);
            Map<Segment, Integer> quota = quotas(scored, affinity, size);
            Map<Segment, Integer> taken = new EnumMap<>(Segment.class);
            boolean progress = true;
            while (progress && out.size() < size) {
                progress = false;
                for (Segment s : scored) {
                    if (out.size() >= size) break;
                    if (taken.getOrDefault(s, 0) >= quota.get(s)) continue;
                    for (Long id : pools.getOrDefault(s, List.of())) {
                        if (out.add(id)) {
                            taken.merge(s, 1, Integer::sum);
                            progress = true;
                            break;
                        }
                    }
                }
            }
            // leftover of scored segments first, then every pool in priority order
            scored.forEach(s -> fill(out, pools.getOrDefault(s, List.of()), size));
        } else {
            primary = Segment.PRIORITY.stream()
                    .filter(s -> !pools.getOrDefault(s, List.of()).isEmpty()).findFirst().orElse(null);
        }
        Segment.PRIORITY.forEach(s -> fill(out, pools.getOrDefault(s, List.of()), size));
        fill(out, newest, size);
        return new Ranking(new ArrayList<>(out), primary);
    }

    /** Largest-remainder allocation of {@code size} slots; remainder ties go to the earlier segment in {@link Segment#SCORED}. */
    private static Map<Segment, Integer> quotas(List<Segment> scored, Map<Segment, Double> scores, int size) {
        Map<Segment, Integer> quota = new EnumMap<>(Segment.class);
        int left = size;
        for (Segment s : scored) {
            int floor = wholeSlots(scores.get(s) * size);
            quota.put(s, floor);
            left -= floor;
        }
        List<Segment> byRemainder = new ArrayList<>(Segment.SCORED.stream().filter(scored::contains).toList());
        // rounded so that floating-point noise does not break a genuine tie
        byRemainder.sort(Comparator.comparingLong((Segment s) -> -Math.round((scores.get(s) * size - wholeSlots(scores.get(s) * size)) * 1e6)));
        for (int i = 0; left > 0 && i < byRemainder.size(); i++, left--) {
            quota.merge(byRemainder.get(i), 1, Integer::sum);
        }
        return quota;
    }

    private static int wholeSlots(double exact) {
        return (int) Math.floor(exact + 1e-9);
    }

    private static void fill(Set<Long> out, List<Long> ids, int size) {
        for (Long id : ids) {
            if (out.size() >= size) return;
            out.add(id);
        }
    }
}
