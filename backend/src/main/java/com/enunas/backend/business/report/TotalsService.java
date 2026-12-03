package com.enunas.backend.business.report;

import com.enunas.backend.business.shared.BerlinMonths;
import com.enunas.backend.brandpartner.brandeconomics.BrandEconomicsRepository;
import com.enunas.backend.business.entry.BusinessEntryRepository;
import com.enunas.backend.business.recurring.RecurringCostRepository;
import com.enunas.backend.business.report.dto.MonthOverview;
import com.enunas.backend.business.report.dto.TotalsResponse;
import com.enunas.backend.payment.alert.PaymentAlertRepository;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.YearMonth;
import java.util.List;
import java.util.Objects;
import java.util.function.Function;
import java.util.stream.Stream;

/** All-time totals: amounts are the sum of the monthly figures, customer counts are distinct over the whole range. */
@Service
@RequiredArgsConstructor
@Transactional(readOnly = true)
public class TotalsService {

    private final OverviewService overview;
    private final LedgerFigures ledger;
    private final BusinessEntryRepository entries;
    private final RecurringCostRepository recurringCosts;
    private final BrandEconomicsRepository brandEconomics;
    private final PaymentAlertRepository alerts;

    public TotalsResponse totals() {
        YearMonth current = BerlinMonths.current();
        YearMonth start = Stream.of(ledger.firstLedgerMonth(), month(entries.firstCountingMonth()),
                        month(recurringCosts.firstMonth()))
                .filter(Objects::nonNull).min(YearMonth::compareTo).orElse(null);
        List<MonthOverview> months = start == null ? List.of()
                : overview.months(start.isAfter(current) ? current : start, current);

        BigDecimal sales = sum(months, MonthOverview::sales);
        BigDecimal commission = sum(months, MonthOverview::commission);
        BigDecimal otherIncome = sum(months, MonthOverview::otherIncome);
        BigDecimal allCosts = sum(months, MonthOverview::allCosts);
        BigDecimal marketing = sum(months, MonthOverview::marketingSpend);
        LedgerFigures.MonthCustomers customers = ledger.customersOverall();

        // start is the real earliest month even when it lies in the future; only the summed range is clamped.
        return new TotalsResponse(start == null ? null : start.toString(), current.toString(),
                OverviewService.money(commission.add(otherIncome).subtract(allCosts)), OverviewService.money(commission),
                OverviewService.money(otherIncome), OverviewService.money(allCosts), OverviewService.money(sales),
                OverviewService.money(marketing), OverviewService.ratio(sales, marketing, 2),
                OverviewService.ratio(commission, marketing, 2),
                customers.newCustomers(), per(marketing, customers.newCustomers()),
                customers.orderingCustomers(), per(allCosts, customers.orderingCustomers()),
                OverviewService.money(ledger.legacyCommissionGross()),
                OverviewService.money(brandEconomics.totalOutstandingDebt()),
                months.stream().filter(m -> !m.inProgress()).filter(m -> m.costsByCategory().stream()
                        .allMatch(c -> c.category().equals(OverviewService.MOLLIE_FEES_CATEGORY)))
                        .map(MonthOverview::month).toList(),
                months.stream().filter(MonthOverview::mollieFeesMissing).map(MonthOverview::month).toList(),
                alerts.countByResolvedAtIsNull());
    }

    private static YearMonth month(LocalDate d) {
        return d == null ? null : YearMonth.from(d);
    }

    private static BigDecimal per(BigDecimal amount, long n) {
        return n > 0 ? OverviewService.money(amount.divide(BigDecimal.valueOf(n), 10, java.math.RoundingMode.HALF_UP)) : null;
    }

    private static BigDecimal sum(List<MonthOverview> months, Function<MonthOverview, BigDecimal> f) {
        return months.stream().map(f).reduce(BigDecimal.ZERO, BigDecimal::add);
    }
}
