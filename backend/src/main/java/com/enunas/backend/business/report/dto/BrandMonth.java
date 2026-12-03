package com.enunas.backend.business.report.dto;

import java.math.BigDecimal;

/** refunds is negative or zero; returnRate = -refunds / gross-before-refunds, null when gross is not positive. */
public record BrandMonth(Long brandId, String brandName, BigDecimal sales, BigDecimal commission, BigDecimal refunds,
                         BigDecimal returnRate, long orders) {}
