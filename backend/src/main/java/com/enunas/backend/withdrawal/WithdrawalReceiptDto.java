package com.enunas.backend.withdrawal;

import java.time.Instant;
import java.util.List;

/** {@code returnNumbers}: returns opened for delivered items. Nothing is refunded at submit time. */
public record WithdrawalReceiptDto(Long declarationId, Instant receivedAt, String orderNumber,
                                   List<String> returnNumbers) {}
