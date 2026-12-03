package com.enunas.backend.business.recurring.dto;

import com.enunas.backend.business.entry.EntryCategory;

import java.math.BigDecimal;
import java.time.YearMonth;

public record ExpectedItem(Long recurringCostId, String supplier, EntryCategory category, YearMonth month,
                           BigDecimal expectedAmount, BigDecimal vatAmount, BigDecimal countedAmount,
                           String channel, String campaign) {}
