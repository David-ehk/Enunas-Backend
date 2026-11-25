package com.enunas.backend.storefront.dto;

import com.enunas.backend.product.dto.ProductResponseDto;
import com.enunas.backend.storefront.Segment;

import java.util.List;

public record RecommendationResponse(boolean personalized, Segment primarySegment, List<ProductResponseDto> products) {
}
