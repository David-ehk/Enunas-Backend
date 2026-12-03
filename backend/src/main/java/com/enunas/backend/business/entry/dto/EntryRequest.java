package com.enunas.backend.business.entry.dto;

import com.enunas.backend.business.entry.EntryCategory;
import com.enunas.backend.business.entry.EntryType;
import com.enunas.backend.business.entry.VatTreatment;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.YearMonth;

/** countingMonth null means the month of entryDate; vatAmount is an optional override. */
public record EntryRequest(EntryType type, EntryCategory category, String supplier, String description, String note,
                           LocalDate entryDate, YearMonth countingMonth, BigDecimal amount,
                           BigDecimal originalAmount, String originalCurrency, VatTreatment vatTreatment,
                           BigDecimal vatRate, BigDecimal vatAmount, String channel, String campaign,
                           String invoiceNumber, String receiptLocation, Boolean paidPrivately) {}
