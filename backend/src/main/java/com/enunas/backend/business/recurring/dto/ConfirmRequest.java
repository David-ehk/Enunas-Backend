package com.enunas.backend.business.recurring.dto;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.YearMonth;

/** amount is the real amount (zero allowed); entryDate defaults to the first of the month; vatAmount optional override. */
public record ConfirmRequest(YearMonth month, BigDecimal amount, LocalDate entryDate, BigDecimal vatAmount,
                             String invoiceNumber, String note) {}
