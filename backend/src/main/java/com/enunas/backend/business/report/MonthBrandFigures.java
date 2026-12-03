package com.enunas.backend.business.report;

import java.math.BigDecimal;
import java.time.YearMonth;

/** grossSales = payments + shipping before refunds; refunds is negative or zero; sales = gross + refunds. */
public record MonthBrandFigures(YearMonth month, Long brandId, String brandName, BigDecimal grossSales,
                                BigDecimal refunds, BigDecimal sales, BigDecimal commission, long orders) {}
