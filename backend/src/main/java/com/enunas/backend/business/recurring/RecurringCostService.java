package com.enunas.backend.business.recurring;

import com.enunas.backend.business.entry.BusinessEntryRepository;
import com.enunas.backend.business.entry.BusinessEntryService;
import com.enunas.backend.business.entry.EntryType;
import com.enunas.backend.business.entry.VatCalculator;
import com.enunas.backend.business.entry.VatResult;
import com.enunas.backend.business.entry.dto.EntryRequest;
import com.enunas.backend.business.entry.dto.EntryResponse;
import com.enunas.backend.business.shared.BerlinMonths;
import com.enunas.backend.business.recurring.dto.ConfirmRequest;
import static com.enunas.backend.business.entry.EntryRules.*;
import com.enunas.backend.business.recurring.dto.ExpectedItem;
import com.enunas.backend.business.recurring.dto.RecurringCostRequest;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.LocalDateTime;
import java.time.YearMonth;

import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import java.util.stream.Collectors;

@Service
@RequiredArgsConstructor
@Transactional
public class RecurringCostService {

    private final RecurringCostRepository costs;
    private final BusinessEntryRepository entries;
    private final BusinessEntryService entryService;

    private record Key(Long recurringCostId, YearMonth month) {}

    public RecurringCost create(RecurringCostRequest r, String adminEmail) {
        RecurringCost c = new RecurringCost();
        c.setCreatedAt(LocalDateTime.now());
        c.setCreatedBy(adminEmail);
        apply(c, r);
        return costs.save(c);
    }

    public RecurringCost update(Long id, RecurringCostRequest r) {
        RecurringCost c = find(id);
        apply(c, r);
        return c;
    }

    @Transactional(readOnly = true)
    public List<RecurringCost> list() {
        return costs.findAll().stream().sorted(Comparator.comparing(RecurringCost::getId)).toList();
    }

    @Transactional(readOnly = true)
    public List<ExpectedItem> expectedFor(YearMonth month) {
        return expectedForRange(month, month).get(month);
    }

    /** Expected items for every month in the range (empty list when none); templates and confirmations load once. */
    @Transactional(readOnly = true)
    public Map<YearMonth, List<ExpectedItem>> expectedForRange(YearMonth from, YearMonth to) {
        List<RecurringCost> templates = costs.findAll().stream()
                .sorted(Comparator.comparing(RecurringCost::getId)).toList();
        Set<Key> confirmed = entries.confirmationsBetween(from.atDay(1), to.atDay(1)).stream()
                .map(c -> new Key(c.recurringCostId(), YearMonth.from(c.month()))).collect(Collectors.toSet());
        Map<YearMonth, List<ExpectedItem>> result = new LinkedHashMap<>();
        for (YearMonth month = from; !month.isAfter(to); month = month.plusMonths(1)) {
            YearMonth m = month;
            result.put(m, templates.stream()
                    .filter(c -> isDue(c, m))
                    .filter(c -> !confirmed.contains(new Key(c.getId(), m)))
                    .map(c -> {
                        VatResult v = VatCalculator.compute(c.getExpectedAmount(), c.getVatTreatment(), c.getVatRate(), null);
                        return new ExpectedItem(c.getId(), c.getSupplier(), c.getCategory(), m, c.getExpectedAmount(),
                                v.vatAmount(), v.countedAmount(), c.getChannel(), c.getCampaign());
                    }).toList());
        }
        return result;
    }

    /** Non-voided entry and recurring-cost supplier names, case-insensitive distinct, alphabetical. */
    @Transactional(readOnly = true)
    public List<String> suppliers() {
        TreeSet<String> names = new TreeSet<>(String.CASE_INSENSITIVE_ORDER);
        names.addAll(entries.activeSuppliers());
        names.addAll(costs.suppliers());
        return List.copyOf(names);
    }

    public EntryResponse confirm(Long id, ConfirmRequest r, String adminEmail) {
        RecurringCost c = find(id);
        if (r.month() == null) throw new IllegalArgumentException("Month is required");
        if (!isDue(c, r.month())) throw new IllegalArgumentException("No expected item for " + r.month());
        if (confirmed(c, r.month())) throw new IllegalStateException("Month " + r.month() + " is already confirmed");
        EntryRequest e = new EntryRequest(EntryType.COST, c.getCategory(), c.getSupplier(), c.getDescription(),
                r.note(), r.entryDate() != null ? r.entryDate() : r.month().atDay(1), r.month(), r.amount(), null,
                null, c.getVatTreatment(), c.getVatRate(), r.vatAmount(), c.getChannel(), c.getCampaign(),
                r.invoiceNumber(), null, false);
        return entryService.createConfirming(e, c.getId(), adminEmail);
    }

    /** Active, within first/last month and not later than the current Berlin month; ignores confirmation. */
    private boolean isDue(RecurringCost c, YearMonth month) {
        return c.isActive()
                && !month.isBefore(YearMonth.from(c.getFirstMonth()))
                && (c.getLastMonth() == null || !month.isAfter(YearMonth.from(c.getLastMonth())))
                && !month.isAfter(BerlinMonths.current());
    }

    private boolean confirmed(RecurringCost c, YearMonth month) {
        return entries.existsByRecurringCostIdAndCountingMonthAndTypeAndVoidedAtIsNull(c.getId(), month.atDay(1), EntryType.COST);
    }

    private RecurringCost find(Long id) {
        return costs.findById(id).orElseThrow(() -> new IllegalArgumentException("Recurring cost not found: " + id));
    }

    private void apply(RecurringCost c, RecurringCostRequest r) {
        if (r.supplier() != null) c.setSupplier(text(r.supplier(), 200, "Supplier"));
        if (r.category() != null) c.setCategory(r.category());
        if (r.expectedAmount() != null) c.setExpectedAmount(money(r.expectedAmount(), "Expected amount"));
        if (r.vatTreatment() != null) c.setVatTreatment(r.vatTreatment());
        if (r.vatRate() != null) c.setVatRate(r.vatRate());
        if (r.channel() != null) c.setChannel(text(r.channel(), 100, "Channel"));
        if (r.campaign() != null) c.setCampaign(text(r.campaign(), 200, "Campaign"));
        if (r.description() != null) c.setDescription(text(r.description(), 500, "Description"));
        if (r.firstMonth() != null) c.setFirstMonth(r.firstMonth().atDay(1));
        if (r.lastMonth() != null) c.setLastMonth(r.lastMonth().atDay(1));
        if (r.active() != null) c.setActive(r.active());

        if (c.getSupplier() == null || c.getSupplier().isBlank()) throw new IllegalArgumentException("Supplier is required");
        if (c.getCategory() == null || !c.getCategory().allowedFor(EntryType.COST)) {
            throw new IllegalArgumentException("A cost category is required");
        }
        if (c.getExpectedAmount() == null) throw new IllegalArgumentException("Expected amount is required");
        if (c.getVatTreatment() == null) throw new IllegalArgumentException("VAT treatment is required");
        if (c.getFirstMonth() == null) throw new IllegalArgumentException("First month is required");
        if (c.getLastMonth() != null && c.getLastMonth().isBefore(c.getFirstMonth())) {
            throw new IllegalArgumentException("Last month is before first month");
        }
        checkChannel(c.getCategory(), c.getChannel());
        c.setVatRate(VatCalculator.compute(c.getExpectedAmount(), c.getVatTreatment(), c.getVatRate(), null).rate());
    }
}
