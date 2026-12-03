package com.enunas.backend.business.recurring.dto;

import com.enunas.backend.business.entry.EntryCategory;
import com.enunas.backend.business.entry.VatTreatment;

import java.math.BigDecimal;
import java.time.YearMonth;

/** On PATCH, non-null fields replace the stored value. lastMonth null means open-ended. */
public record RecurringCostRequest(String supplier, EntryCategory category, BigDecimal expectedAmount,
                                   VatTreatment vatTreatment, BigDecimal vatRate, String channel, String campaign,
                                   String description, YearMonth firstMonth, YearMonth lastMonth, Boolean active) {}
