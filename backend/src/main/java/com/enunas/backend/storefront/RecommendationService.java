package com.enunas.backend.storefront;

import com.enunas.backend.order.OrderItemRepository;
import com.enunas.backend.order.OrderStatus;
import com.enunas.backend.order.PurchasedLineRow;
import com.enunas.backend.product.Product;
import com.enunas.backend.product.ProductRepository;
import com.enunas.backend.product.ProductService;
import com.enunas.backend.product.dto.ProductResponseDto;
import com.enunas.backend.storefront.dto.RecommendationResponse;
import com.enunas.backend.user.Role;
import com.enunas.backend.user.User;
import lombok.RequiredArgsConstructor;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Sort;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.Clock;
import java.time.LocalDateTime;
import java.util.*;
import java.util.function.Function;
import java.util.stream.Collectors;

@Service
@RequiredArgsConstructor
@EnableConfigurationProperties(RecommendationProperties.class)
public class RecommendationService {

    private final CurationService curationService;
    private final ProductService productService;
    private final ProductRepository productRepository;
    private final OrderItemRepository orderItemRepository;
    private final RecommendationProperties props;
    private final Clock clock;

    @Transactional(readOnly = true)
    public RecommendationResponse recommend(User viewer, int size, Long excludeProductId) {
        size = Math.max(1, Math.min(24, size));

        List<PurchasedLineRow> rows = viewer != null && viewer.getRole() == Role.CUSTOMER
                ? orderItemRepository.findPurchasedLineRows(viewer.getId(), OrderStatus.PAID_ORDER_STATUSES)
                : List.of();
        Set<Long> purchased = rows.stream().map(PurchasedLineRow::productId).collect(Collectors.toSet());
        Map<Segment, Double> affinity = affinity(rows, purchased);

        Map<Segment, List<Long>> pools = curationService.recommendationPools();
        List<ProductResponseDto> newestProducts = productService
                .getActiveProducts(PageRequest.of(0, size + purchased.size() + 1, Sort.by(Sort.Direction.DESC, "id")))
                .getContent();
        List<Long> newest = newestProducts.stream().map(ProductResponseDto::getId).toList();

        // Newest are already visible and built; only the other curated picks still need loading.
        Map<Long, ProductResponseDto> visible = newestProducts.stream()
                .collect(Collectors.toMap(ProductResponseDto::getId, Function.identity()));
        List<Long> curatedOnly = pools.values().stream().flatMap(List::stream)
                .filter(id -> !visible.containsKey(id)).distinct().toList();
        productService.getVisibleInOrder(curatedOnly).forEach(p -> visible.put(p.getId(), p));

        Map<Segment, List<Long>> filteredPools = new EnumMap<>(Segment.class);
        pools.forEach((s, ids) -> filteredPools.put(s, usable(ids, visible, purchased, excludeProductId)));
        RecommendationRanker.Ranking ranking = RecommendationRanker.rank(
                filteredPools, affinity, usable(newest, visible, purchased, excludeProductId), size);

        return new RecommendationResponse(!affinity.isEmpty(), ranking.primarySegment(),
                ranking.productIds().stream().map(visible::get).toList());
    }

    private static List<Long> usable(List<Long> ids, Map<Long, ProductResponseDto> visible, Set<Long> purchased, Long exclude) {
        return ids.stream().filter(id -> visible.containsKey(id) && !purchased.contains(id) && !id.equals(exclude)).toList();
    }

    private Map<Segment, Double> affinity(List<PurchasedLineRow> rows, Set<Long> purchased) {
        if (rows.isEmpty()) return Map.of();
        Map<Long, Set<Segment>> segments = productRepository.findAllById(purchased).stream()
                .collect(Collectors.toMap(Product::getId, p -> p.getCatalogueCategory().stream()
                        .flatMap(c -> Segment.of(c).stream()).filter(Segment.SCORED::contains).collect(Collectors.toSet())));
        List<QualifyingLine> lines = new ArrayList<>();
        for (PurchasedLineRow r : rows) {
            long effective = r.quantity() - r.returnedQuantity();
            if (effective <= 0) continue;
            BigDecimal amount = r.lineTotal().multiply(BigDecimal.valueOf(effective))
                    .divide(BigDecimal.valueOf(r.quantity()), 2, RoundingMode.HALF_UP);
            lines.add(new QualifyingLine(r.productId(), segments.getOrDefault(r.productId(), Set.of()), amount, r.paidAt()));
        }
        return AffinityCalculator.computeAffinity(lines, LocalDateTime.now(clock), props);
    }
}
