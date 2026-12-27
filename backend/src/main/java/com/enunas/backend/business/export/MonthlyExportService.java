package com.enunas.backend.business.export;

import com.enunas.backend.business.entry.BusinessEntryService;
import com.enunas.backend.business.entry.EntryFilter;
import com.enunas.backend.business.entry.EntryHistoryRepository;
import com.enunas.backend.business.entry.dto.EntryResponse;
import com.enunas.backend.business.excluded.ExcludedOrderService;
import com.enunas.backend.business.recurring.RecurringCostService;
import com.enunas.backend.business.report.OverviewService;
import com.enunas.backend.business.report.dto.MonthOverview;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.time.YearMonth;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.LinkedHashMap;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;

import static com.enunas.backend.business.shared.CsvCells.cell;
import static com.enunas.backend.business.shared.CsvCells.number;

/** Monthly backup: a ZIP of CSVs the owner keeps outside the database. */
@Service
@RequiredArgsConstructor
public class MonthlyExportService {

    private final OverviewService overview;
    private final BusinessEntryService entryService;
    private final EntryHistoryRepository history;
    private final RecurringCostService recurringCosts;
    private final ExcludedOrderService excludedOrders;

    @Transactional(readOnly = true)
    public byte[] zip(YearMonth month) {
        List<EntryResponse> entries = entryService.list(
                new EntryFilter(null, month, month, null, null, null, null, true));
        Map<String, String> files = new LinkedHashMap<>();
        MonthOverview m = overview.months(month, month).get(0);
        files.put("overview.csv", overviewCsv(m));
        files.put("overview-breakdown.csv", breakdownCsv(m));
        files.put("entries.csv", entriesCsv(entries));
        files.put("entry-history.csv", historyCsv(entries));
        files.put("recurring-costs.csv", recurringCsv());
        files.put("excluded-orders.csv", excludedCsv());

        ByteArrayOutputStream out = new ByteArrayOutputStream();
        try (ZipOutputStream zip = new ZipOutputStream(out, StandardCharsets.UTF_8)) {
            for (var f : files.entrySet()) {
                zip.putNextEntry(new ZipEntry(f.getKey()));
                zip.write(f.getValue().getBytes(StandardCharsets.UTF_8));
                zip.closeEntry();
            }
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
        return out.toByteArray();
    }

    @Transactional(readOnly = true)
    public String entriesCsv(EntryFilter filter) {
        return entriesCsv(entryService.list(filter));
    }

    private String entriesCsv(List<EntryResponse> entries) {
        return csv(List.of("id", "type", "category", "supplier", "description", "note", "entryDate", "countingMonth",
                        "amount", "originalAmount", "originalCurrency", "vatTreatment", "vatRate", "vatAmount",
                        "countedAmount", "channel", "campaign", "invoiceNumber", "receiptLocation", "paidPrivately",
                        "voided"),
                entries.stream().map(e -> List.of(String.valueOf(e.id()), String.valueOf(e.type()),
                        String.valueOf(e.category()), cell(e.supplier()), cell(e.description()), cell(e.note()),
                        String.valueOf(e.entryDate()), String.valueOf(e.countingMonth()), number(e.amount()),
                        number(e.originalAmount()), cell(e.originalCurrency()), String.valueOf(e.vatTreatment()),
                        number(e.vatRate()), number(e.vatAmount()), number(e.countedAmount()), cell(e.channel()),
                        cell(e.campaign()), cell(e.invoiceNumber()), cell(e.receiptLocation()),
                        String.valueOf(e.paidPrivately()), String.valueOf(e.voidedAt() != null))).toList());
    }

    private String overviewCsv(MonthOverview m) {
        return csv(List.of("month", "inProgress", "canStillChange", "sales", "commission", "otherIncome", "allCosts",
                        "leftOver", "marketingSpend", "roasOnSales", "roasOnCommission", "orders", "newCustomers",
                        "costPerNewCustomer", "orderingCustomers", "allCostsPerOrderingCustomer", "platformDiscounts",
                        "excludedSales", "mollieFees", "mollieFeesMissing", "unconfirmed", "returnRate",
                        "moneyPerOrder", "commissionRate", "upsellOrders", "upsellCost"),
                List.of(List.of(cell(m.month()), String.valueOf(m.inProgress()), String.valueOf(m.canStillChange()),
                        number(m.sales()), number(m.commission()), number(m.otherIncome()), number(m.allCosts()),
                        number(m.leftOver()), number(m.marketingSpend()), number(m.roasOnSales()),
                        number(m.roasOnCommission()), String.valueOf(m.orders()), String.valueOf(m.newCustomers()),
                        number(m.costPerNewCustomer()), String.valueOf(m.orderingCustomers()),
                        number(m.allCostsPerOrderingCustomer()), number(m.platformDiscounts()),
                        number(m.excludedSales()), number(m.mollieFees()), String.valueOf(m.mollieFeesMissing()),
                        number(m.unconfirmed()), number(m.returnRate()), number(m.moneyPerOrder()),
                        number(m.commissionRate()), String.valueOf(m.upsellOrders()), number(m.upsellCost()))));
    }

    /** Long format: one row per category, supplier, expected item and brand of the month. */
    private String breakdownCsv(MonthOverview m) {
        List<List<String>> rows = new ArrayList<>();
        m.costsByCategory().forEach(c -> rows.add(breakdownRow("CATEGORY", c.category(), c.amount(), null, null,
                null, null, "", "")));
        m.costsBySupplier().forEach(s -> rows.add(breakdownRow("SUPPLIER", s.supplier(), s.amount(), null, null,
                null, null, "", "")));
        m.expectedItems().forEach(i -> rows.add(breakdownRow("EXPECTED", i.supplier(), i.countedAmount(), null, null,
                null, null, "", "")));
        m.brands().forEach(b -> rows.add(breakdownRow("BRAND", b.brandName(), null, b.sales(), b.commission(),
                b.refunds(), b.returnRate(), String.valueOf(b.orders()), String.valueOf(b.brandId()))));
        return csv(List.of("section", "name", "amount", "sales", "commission", "refunds", "returnRate", "orders",
                "brandId"), rows);
    }

    private static List<String> breakdownRow(String section, String name, BigDecimal amount, BigDecimal sales,
                                             BigDecimal commission, BigDecimal refunds, BigDecimal returnRate,
                                             String orders, String brandId) {
        return List.of(section, cell(name), number(amount), number(sales), number(commission), number(refunds),
                number(returnRate), orders, brandId);
    }

    private String historyCsv(List<EntryResponse> entries) {
        List<List<String>> rows = new ArrayList<>();
        for (EntryResponse e : entries) {
            history.findByEntryIdOrderByIdDesc(e.id()).forEach(h -> rows.add(List.of(String.valueOf(e.id()),
                    String.valueOf(h.getChangedAt()), cell(h.getAdminEmail()), cell(h.getAction()),
                    cell(h.getPreviousValues()))));
        }
        return csv(List.of("entryId", "changedAt", "adminEmail", "action", "previousValues"), rows);
    }

    private String recurringCsv() {
        return csv(List.of("id", "supplier", "category", "description", "expectedAmount", "vatTreatment", "vatRate",
                        "channel", "campaign", "firstMonth", "lastMonth", "active"),
                recurringCosts.list().stream().map(c -> List.of(String.valueOf(c.getId()), cell(c.getSupplier()),
                        String.valueOf(c.getCategory()), cell(c.getDescription()), number(c.getExpectedAmount()),
                        String.valueOf(c.getVatTreatment()), number(c.getVatRate()), cell(c.getChannel()),
                        cell(c.getCampaign()), java.time.YearMonth.from(c.getFirstMonth()).toString(),
                        c.getLastMonth() == null ? "" : java.time.YearMonth.from(c.getLastMonth()).toString(),
                        String.valueOf(c.isActive()))).toList());
    }

    private String excludedCsv() {
        return csv(List.of("orderId", "orderNumber", "reason", "excludedBy", "excludedAt"),
                excludedOrders.list().stream().map(e -> List.of(String.valueOf(e.orderId()), cell(e.orderNumber()),
                        cell(e.reason()), cell(e.excludedBy()), String.valueOf(e.excludedAt()))).toList());
    }

    private static String csv(List<String> header, List<List<String>> rows) {
        StringBuilder sb = new StringBuilder(String.join(",", header)).append('\n');
        rows.forEach(r -> sb.append(String.join(",", r)).append('\n'));
        return sb.toString();
    }
}
