package com.enunas.backend.order;

import java.math.BigDecimal;
import java.time.LocalDateTime;

/** A PENDING order as {@link OrderExpiryService} needs it. {@code transactionId} is null when no provider payment is known. */
public record UnpaidOrder(Long orderId, String orderNumber, String transactionId, BigDecimal amount,
                          LocalDateTime createdAt) {}
