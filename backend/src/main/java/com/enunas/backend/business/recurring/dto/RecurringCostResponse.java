package com.enunas.backend.business.recurring.dto;

import com.enunas.backend.business.entry.EntryCategory;
import com.enunas.backend.business.entry.VatTreatment;
import com.enunas.backend.business.recurring.RecurringCost;

import java.math.BigDecimal;
import java.time.YearMonth;

public record RecurringCostResponse(Long id, String supplier, EntryCategory category, BigDecimal expectedAmount,
                                    VatTreatment vatTreatment, BigDecimal vatRate, String channel, String campaign,
                                    String description, YearMonth firstMonth, YearMonth lastMonth, boolean active) {

    public static RecurringCostResponse from(RecurringCost c) {
        return new RecurringCostResponse(c.getId(), c.getSupplier(), c.getCategory(), c.getExpectedAmount(),
                c.getVatTreatment(), c.getVatRate(), c.getChannel(), c.getCampaign(), c.getDescription(),
                YearMonth.from(c.getFirstMonth()),
                c.getLastMonth() == null ? null : YearMonth.from(c.getLastMonth()), c.isActive());
    }
}
