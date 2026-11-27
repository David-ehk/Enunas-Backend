package com.enunas.backend.storefront;

import com.enunas.backend.product.ProductRepository;
import com.enunas.backend.storefront.dto.CurationData;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.*;
import java.util.stream.Collectors;

@Service
@RequiredArgsConstructor
public class CurationService {

    private static final String TRENDY = "trendy";
    private static final String DROPS = "drops";
    private static final String CART_UPSELL = "cartUpsell";
    private static final Map<Segment, String> REC_SECTIONS = Arrays.stream(Segment.values())
            .collect(Collectors.toMap(s -> s, s -> "recommendations:" + s.key(),
                    (x, y) -> x, () -> new EnumMap<>(Segment.class)));

    private final CurationItemRepository itemRepository;
    private final ProductRepository productRepository;

    /** Admin view: every stored id, visible or not. */
    @Transactional(readOnly = true)
    public CurationData get() {
        return toData(sections());
    }

    /** Public view: each list reduced to storefront-visible products, order preserved. */
    @Transactional(readOnly = true)
    public CurationData getPublic() {
        Map<String, List<Long>> sections = sections();
        Set<Long> visible = productRepository.findStorefrontVisibleIds(
                sections.values().stream().flatMap(List::stream).collect(Collectors.toSet()));
        sections.replaceAll((k, ids) -> ids.stream().filter(visible::contains).toList());
        return toData(sections);
    }

    /** Raw ids per segment, admin order. */
    @Transactional(readOnly = true)
    public Map<Segment, List<Long>> recommendationPools() {
        Map<String, List<Long>> sections = sections();
        Map<Segment, List<Long>> pools = new EnumMap<>(Segment.class);
        REC_SECTIONS.forEach((segment, name) -> pools.put(segment, sections.get(name)));
        return pools;
    }

    /** Replaces every list, except that a null {@code cartUpsell} keeps the saved one. */
    @Transactional
    public CurationData replace(CurationData data) {
        Map<String, List<Long>> sections = new LinkedHashMap<>();
        sections.put(TRENDY, parse(TRENDY, data.trendy()));
        sections.put(DROPS, parse(DROPS, data.drops()));
        Map<String, List<String>> recs = data.recommendations() == null ? Map.of() : data.recommendations();
        for (String key : recs.keySet()) {
            if (Segment.fromKey(key).isEmpty()) throw new IllegalArgumentException("Unknown segment: " + key);
        }
        REC_SECTIONS.forEach((segment, name) -> sections.put(name, parse(segment.key(), recs.get(segment.key()))));
        sections.put(CART_UPSELL, parse(CART_UPSELL, data.cartUpsell()));

        Set<Long> unknown = sections.values().stream().flatMap(List::stream)
                .collect(Collectors.toCollection(TreeSet::new));
        productRepository.findAllById(unknown).forEach(p -> unknown.remove(p.getId()));
        if (!unknown.isEmpty()) throw new IllegalArgumentException("Unknown product ids: " + unknown);

        itemRepository.lockForReplace();
        // The admin frontend does not send cartUpsell yet: leave those rows alone rather than erase them.
        if (data.cartUpsell() == null) itemRepository.deleteAllExceptSection(CART_UPSELL);
        else itemRepository.deleteAllInBatch();
        List<CurationItem> rows = new ArrayList<>();
        sections.forEach((section, ids) -> {
            for (int i = 0; i < ids.size(); i++) rows.add(new CurationItem(section, i, ids.get(i)));
        });
        itemRepository.saveAll(rows);
        return toData(sections()); // re-read: a kept cartUpsell is not in the request
    }

    /** Every section key present (empty if nothing stored), ids in stored order. */
    private Map<String, List<Long>> sections() {
        Map<String, List<Long>> sections = new LinkedHashMap<>();
        sections.put(TRENDY, new ArrayList<>());
        sections.put(DROPS, new ArrayList<>());
        sections.put(CART_UPSELL, new ArrayList<>());
        REC_SECTIONS.values().forEach(name -> sections.put(name, new ArrayList<>()));
        for (CurationItem item : itemRepository.findAllByOrderBySectionAscPositionAsc()) {
            List<Long> ids = sections.get(item.getSection());
            if (ids != null) ids.add(item.getProductId()); // stale key (retired segment): ignored, dropped on next save
        }
        return sections;
    }

    /** Null becomes empty; non-numeric is a 400; duplicates dropped, first occurrence wins. */
    private static List<Long> parse(String label, List<String> raw) {
        if (raw == null) return List.of();
        Set<Long> ids = new LinkedHashSet<>();
        for (String s : raw) {
            try {
                ids.add(Long.valueOf(s));
            } catch (NumberFormatException e) {
                throw new IllegalArgumentException("Non-numeric product id in " + label + ": " + s);
            }
        }
        return List.copyOf(ids);
    }

    private static CurationData toData(Map<String, List<Long>> sections) {
        Map<String, List<String>> recs = new LinkedHashMap<>();
        REC_SECTIONS.forEach((segment, name) -> recs.put(segment.key(), strings(sections.get(name))));
        return new CurationData(strings(sections.get(TRENDY)), strings(sections.get(DROPS)), recs,
                strings(sections.get(CART_UPSELL)));
    }

    private static List<String> strings(List<Long> ids) {
        return ids.stream().map(String::valueOf).toList();
    }
}
