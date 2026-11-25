package com.enunas.backend.order;

import java.math.BigDecimal;
import java.time.LocalDateTime;

/** One non-cancelled line of a paid order; returnedQuantity counts only RECEIVED/REFUNDED returns. */
public record PurchasedLineRow(Long productId, BigDecimal lineTotal, Integer quantity,
                               Long returnedQuantity, LocalDateTime paidAt) {}
