package com.enunas.backend.business.report.dto;

import java.math.BigDecimal;

public record BreakEven(String month, BigDecimal fixedCosts, BigDecimal recurringOtherIncome,
                        BigDecimal commissionNeeded, BigDecimal effectiveCommissionRate, BigDecimal salesNeeded) {}
