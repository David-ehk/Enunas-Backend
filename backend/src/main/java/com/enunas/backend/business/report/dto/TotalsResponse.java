package com.enunas.backend.business.report.dto;

import java.math.BigDecimal;
import java.util.List;

public record TotalsResponse(String start, String through,
        BigDecimal leftOver, BigDecimal commission, BigDecimal otherIncome, BigDecimal allCosts, BigDecimal sales,
        BigDecimal marketingSpend, BigDecimal roasOnSales, BigDecimal roasOnCommission,
        long newCustomers, BigDecimal costPerNewCustomer, long orderingCustomers, BigDecimal allCostsPerOrderingCustomer,
        BigDecimal legacyCommissionGross, BigDecimal unrecoveredBrandDebt,
        List<String> monthsWithoutCosts, List<String> monthsWithMollieFeesMissing, long openPaymentAlerts) {}
