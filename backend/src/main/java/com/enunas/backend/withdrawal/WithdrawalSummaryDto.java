package com.enunas.backend.withdrawal;

import java.time.Instant;
import java.util.List;

/** {@code refundOpen}: at least one item is withdrawn, not shipped and not refunded yet; show the refund button. */
public record WithdrawalSummaryDto(Long declarationId, String orderNumber, String email, Instant receivedAt,
                                   List<WithdrawalItemDto> items, boolean refundOpen, String note) {}
