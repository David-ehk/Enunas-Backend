package com.enunas.backend.business.report;

import java.math.BigDecimal;
import java.time.YearMonth;

public record MonthExcluded(YearMonth month, BigDecimal excludedSales) {}
