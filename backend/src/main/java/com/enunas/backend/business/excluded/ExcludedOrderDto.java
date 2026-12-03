package com.enunas.backend.business.excluded;

import java.time.LocalDateTime;

public record ExcludedOrderDto(Long orderId, String orderNumber, String reason, String excludedBy,
                               LocalDateTime excludedAt) {
}
