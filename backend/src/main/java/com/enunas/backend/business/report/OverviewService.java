package com.enunas.backend.business.report;

import com.enunas.backend.business.shared.BerlinMonths;
import com.enunas.backend.business.entry.BusinessEntryRepository;
import com.enunas.backend.business.entry.BusinessEntryRepository.EntrySum;
import com.enunas.backend.business.entry.EntryCategory;
import com.enunas.backend.business.entry.EntryType;
import com.enunas.backend.business.recurring.RecurringCostService;
import com.enunas.backend.business.recurring.dto.ExpectedItem;
import com.enunas.backend.business.report.dto.*;
import com.enunas.backend.settlement.accounting.SettlementAccountingInput;
import com.enunas.backend.settlement.accounting.SettlementAccountingInputRepository;
import lombok.RequiredArgsConstructor;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.YearMonth;
import java.util.*;
import java.util.stream.Collectors;

/** Monthly figures assembled in Java from one ledger call and one grouped entry-sum call per request. */
@Service
@RequiredArgsConstructor
@Transactional(readOnly = true)
public class OverviewService {

    static final int MAX_MONTHS = 24;
    /** Synthetic costsByCategory row for Mollie fees; not an EntryCategory. */
    static final String MOLLIE_FEES_CATEGORY = "MOLLIE_FEES";

    private final LedgerFigures ledger;
    private final BusinessEntryRepository entries;
    private final RecurringCostService recurring;
    private final SettlementAccountingInputRepository mollieInputs;

    @Value("${enunas.platform.commission-rate:0.18}")
    private BigDecimal defaultCommissionRate;

    @Value("${enunas.business.return-period-days:14}")
    private int returnPeriodDays;

    public OverviewResponse overview(YearMonth from, YearMonth to) {
        if (BerlinMonths.range(from, to).size() > MAX_MONTHS) {
            throw new IllegalArgumentException("Range must not exceed " + MAX_MONTHS + " months");
        }
        List<MonthOverview> months = months(from, to);
        return new OverviewResponse(from.toString(), to.toString(), months, breakEven(BerlinMonths.current(), months));
    }

    /** No month cap. Months without data still appear (zeros, null ratios). */
    public List<MonthOverview> months(YearMonth from, YearMonth to) {
        List<YearMonth> range = BerlinMonths.range(from, to);
        Map<YearMonth, List<MonthBrandFigures>> brands =
                ledger.salesByMonthAndBrand(from, to).stream().collect(Collectors.groupingBy(MonthBrandFigures::month));
        Map<YearMonth, Long> orders = ledger.ordersByMonth(from, to);
        Map<YearMonth, BigDecimal> excluded = new HashMap<>();
        ledger.excludedSalesByMonth(from, to).forEach(e -> excluded.put(e.month(), e.excludedSales()));
        Map<YearMonth, List<EntrySum>> sums = entries.sumsBetween(from.atDay(1), to.atDay(1)).stream()
                .collect(Collectors.groupingBy(s -> YearMonth.from(s.month())));
        Map<String, BigDecimal> mollie = new HashMap<>();
        for (SettlementAccountingInput i : mollieInputs.findByPeriodIn(range.stream().map(YearMonth::toString).toList())) {
            if (i.getMollieFees() != null) mollie.put(i.getPeriod(), i.getMollieFees());
        }
        Map<YearMonth, LedgerFigures.MonthCustomers> customers = ledger.customersByMonth(from, to).stream()
                .collect(Collectors.toMap(LedgerFigures.MonthCustomers::month, c -> c));
        Map<YearMonth, BigDecimal> platformDiscounts = ledger.platformDiscountsByMonth(from, to);
        Map<YearMonth, LedgerFigures.MonthUpsell> upsells = ledger.upsellByMonth(from, to);
        Set<YearMonth> canStillChange = ledger.monthsThatCanStillChange(from, to, returnPeriodDays);

        Map<YearMonth, List<ExpectedItem>> expected = recurring.expectedForRange(from, to);
        YearMonth current = BerlinMonths.current();
        List<MonthOverview> result = new ArrayList<>();
        for (YearMonth m : range) {
            result.add(assemble(m, m.equals(current), canStillChange.contains(m),
                    brands.getOrDefault(m, List.of()), orders.getOrDefault(m, 0L),
                    excluded.getOrDefault(m, BigDecimal.ZERO), sums.getOrDefault(m, List.of()),
                    mollie.get(m.toString()), customers.containsKey(m) ? customers.get(m).newCustomers() : 0L,
                    customers.containsKey(m) ? customers.get(m).orderingCustomers() : 0L,
                    platformDiscounts.getOrDefault(m, BigDecimal.ZERO),
                    upsells.getOrDefault(m, LedgerFigures.MonthUpsell.NONE), expected.get(m)));
        }
        return result;
    }

    private MonthOverview assemble(YearMonth m, boolean inProgress, boolean canStillChange,
                                   List<MonthBrandFigures> brandRows, long orders, BigDecimal excludedSales,
                                   List<EntrySum> sums, BigDecimal mollieFees, long newCustomers,
                                   long orderingCustomers, BigDecimal platformDiscounts,
                                   LedgerFigures.MonthUpsell upsell,
                                   List<ExpectedItem> expected) {
        BigDecimal sales = sum(brandRows, MonthBrandFigures::sales);
        BigDecimal commission = sum(brandRows, MonthBrandFigures::commission);
        BigDecimal gross = sum(brandRows, MonthBrandFigures::grossSales);
        BigDecimal refunds = sum(brandRows, MonthBrandFigures::refunds);

        BigDecimal otherIncome = BigDecimal.ZERO;
        Map<String, BigDecimal> byCategory = new LinkedHashMap<>();
        Map<String, BigDecimal> bySupplier = new LinkedHashMap<>();
        BigDecimal marketing = BigDecimal.ZERO;
        for (EntrySum s : sums) {
            if (s.type() == EntryType.INCOME) {
                otherIncome = otherIncome.add(s.counted());
            } else {
                byCategory.merge(s.category().name(), s.counted(), BigDecimal::add);
                bySupplier.merge(s.supplier(), s.counted(), BigDecimal::add);
                if (isMarketing(s.category())) marketing = marketing.add(s.counted());
            }
        }
        BigDecimal unconfirmed = BigDecimal.ZERO;
        for (ExpectedItem e : expected) {
            unconfirmed = unconfirmed.add(e.countedAmount());
            byCategory.merge(e.category().name(), e.countedAmount(), BigDecimal::add);
            bySupplier.merge(e.supplier(), e.countedAmount(), BigDecimal::add);
            if (isMarketing(e.category())) marketing = marketing.add(e.countedAmount());
        }
        if (mollieFees != null && mollieFees.signum() != 0) {
            byCategory.merge(MOLLIE_FEES_CATEGORY, mollieFees, BigDecimal::add);
            bySupplier.merge("Mollie", mollieFees, BigDecimal::add);
        }
        BigDecimal allCosts = byCategory.values().stream().reduce(BigDecimal.ZERO, BigDecimal::add);
        boolean feesMissing = !inProgress && sales.signum() != 0 && mollieFees == null;
        BigDecimal moneyPerOrder = null;
        if (orders > 0 && mollieFees != null) {
            moneyPerOrder = money(commission.subtract(mollieFees).divide(BigDecimal.valueOf(orders), 10, RoundingMode.HALF_UP));
        }
        List<BrandMonth> brands = brandRows.stream().map(b -> new BrandMonth(b.brandId(), b.brandName(),
                money(b.sales()), money(b.commission()), money(b.refunds()), returnRate(b.refunds(), b.grossSales()),
                b.orders())).toList();

        return new MonthOverview(m.toString(), inProgress, canStillChange,
                money(sales), money(commission), money(otherIncome), money(allCosts),
                money(commission.add(otherIncome).subtract(allCosts)), money(marketing),
                ratio(sales, marketing, 2), ratio(commission, marketing, 2), orders, newCustomers,
                newCustomers > 0 ? money(marketing.divide(BigDecimal.valueOf(newCustomers), 10, RoundingMode.HALF_UP)) : null,
                orderingCustomers,
                orderingCustomers > 0 ? money(allCosts.divide(BigDecimal.valueOf(orderingCustomers), 10, RoundingMode.HALF_UP)) : null,
                money(platformDiscounts), upsell.orders(), money(upsell.cost()), money(excludedSales), mollieFees == null ? null : money(mollieFees), feesMissing,
                money(unconfirmed), expected, amounts(byCategory, CategoryAmount::new), amounts(bySupplier, SupplierAmount::new),
                returnRate(refunds, gross), moneyPerOrder, ratio(commission, sales, 4), brands);
    }

    private BreakEven breakEven(YearMonth month, List<MonthOverview> loaded) {
        BigDecimal commissionRate = loaded.stream().filter(o -> o.month().equals(month.toString())).findFirst()
                .orElseGet(() -> months(month, month).get(0)).commissionRate();
        BigDecimal fixed = entries.recurringCostsCounted(month.atDay(1));
        for (ExpectedItem e : recurring.expectedFor(month)) fixed = fixed.add(e.countedAmount());
        BigDecimal recurringOtherIncome = BigDecimal.ZERO;   // recurring costs are cost-only in Phase 1
        BigDecimal needed = fixed.subtract(recurringOtherIncome);
        BigDecimal rate = commissionRate != null ? commissionRate : defaultCommissionRate;
        return new BreakEven(month.toString(), money(fixed), money(recurringOtherIncome), money(needed),
                rate.setScale(4, RoundingMode.HALF_UP), ratio(needed, rate, 2));
    }

    private static boolean isMarketing(EntryCategory c) {
        return c == EntryCategory.ADS || c == EntryCategory.CREATORS;
    }

    private static <T> BigDecimal sum(List<T> rows, java.util.function.Function<T, BigDecimal> f) {
        return rows.stream().map(f).reduce(BigDecimal.ZERO, BigDecimal::add);
    }

    static BigDecimal money(BigDecimal v) {
        return v.setScale(2, RoundingMode.HALF_UP);
    }

    /** a / b, null when b is zero or negative. */
    static BigDecimal ratio(BigDecimal a, BigDecimal b, int scale) {
        return b.signum() > 0 ? a.divide(b, scale, RoundingMode.HALF_UP) : null;
    }

    private static BigDecimal returnRate(BigDecimal refunds, BigDecimal gross) {
        return ratio(refunds.negate(), gross, 4);
    }

    private static <T> List<T> amounts(Map<String, BigDecimal> map, java.util.function.BiFunction<String, BigDecimal, T> f) {
        return map.entrySet().stream()
                .sorted(Map.Entry.<String, BigDecimal>comparingByValue().reversed())
                .map(e -> f.apply(e.getKey(), money(e.getValue()))).toList();
    }
}
