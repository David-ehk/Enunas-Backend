package com.enunas.backend.admin.dto;

import com.enunas.backend.product.Product;

import java.time.Instant;
import java.util.List;

public record SafetyIncompleteProductDto(
        Long productId, String productName, Long brandId, String brandName,
        List<String> missingFields, Instant safetyReminderSentAt) {

    public static SafetyIncompleteProductDto of(Product p) {
        return new SafetyIncompleteProductDto(p.getId(), p.getName(), p.getBrand().getId(),
                p.getBrand().getBrandName(), p.missingSafetyFields(), p.getBrand().getSafetyReminderSentAt());
    }
}
