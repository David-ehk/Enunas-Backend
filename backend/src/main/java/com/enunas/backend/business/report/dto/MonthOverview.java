package com.enunas.backend.business.report.dto;

import com.enunas.backend.business.recurring.dto.ExpectedItem;

import java.math.BigDecimal;
import java.util.List;

public record MonthOverview(String month, boolean inProgress, boolean canStillChange,
                            BigDecimal sales, BigDecimal commission, BigDecimal otherIncome, BigDecimal allCosts,
                            BigDecimal leftOver, BigDecimal marketingSpend, BigDecimal roasOnSales,
                            BigDecimal roasOnCommission, long orders, long newCustomers,
                            BigDecimal costPerNewCustomer, long orderingCustomers,
                            BigDecimal allCostsPerOrderingCustomer, BigDecimal platformDiscounts,
                            long upsellOrders, BigDecimal upsellCost,
                            BigDecimal excludedSales, BigDecimal mollieFees, boolean mollieFeesMissing,
                            BigDecimal unconfirmed, List<ExpectedItem> expectedItems,
                            List<CategoryAmount> costsByCategory, List<SupplierAmount> costsBySupplier,
                            BigDecimal returnRate, BigDecimal moneyPerOrder, BigDecimal commissionRate,
                            List<BrandMonth> brands) {}
