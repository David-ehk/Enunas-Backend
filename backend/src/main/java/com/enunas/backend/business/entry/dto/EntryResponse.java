package com.enunas.backend.business.entry.dto;

import com.enunas.backend.business.entry.BusinessEntry;
import com.enunas.backend.business.entry.EntryCategory;
import com.enunas.backend.business.entry.EntryType;
import com.enunas.backend.business.entry.VatTreatment;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.YearMonth;
import java.util.List;

public record EntryResponse(Long id, EntryType type, EntryCategory category, String supplier, String description,
                            String note, LocalDate entryDate, YearMonth countingMonth, BigDecimal amount,
                            BigDecimal originalAmount, String originalCurrency, VatTreatment vatTreatment,
                            BigDecimal vatRate, BigDecimal vatAmount, BigDecimal countedAmount, String channel,
                            String campaign, String invoiceNumber, String receiptLocation, boolean paidPrivately,
                            Long recurringCostId, LocalDateTime voidedAt, String voidedBy, String voidReason,
                            LocalDateTime createdAt, String createdBy, List<String> duplicateWarnings) {

    public static EntryResponse from(BusinessEntry e, List<String> warnings) {
        return new EntryResponse(e.getId(), e.getType(), e.getCategory(), e.getSupplier(), e.getDescription(),
                e.getNote(), e.getEntryDate(), YearMonth.from(e.getCountingMonth()), e.getAmount(),
                e.getOriginalAmount(), e.getOriginalCurrency(), e.getVatTreatment(), e.getVatRate(),
                e.getVatAmount(), e.getCountedAmount(), e.getChannel(), e.getCampaign(), e.getInvoiceNumber(),
                e.getReceiptLocation(), e.isPaidPrivately(), e.getRecurringCostId(), e.getVoidedAt(),
                e.getVoidedBy(), e.getVoidReason(), e.getCreatedAt(), e.getCreatedBy(), warnings);
    }
}
