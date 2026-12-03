package com.enunas.backend.business.entry;

import com.enunas.backend.business.entry.dto.EntryHistoryDto;
import com.enunas.backend.business.entry.dto.EntryRequest;
import com.enunas.backend.business.entry.dto.EntryResponse;
import static com.enunas.backend.business.entry.EntryRules.checkChannel;
import static com.enunas.backend.business.entry.EntryRules.money;
import static com.enunas.backend.business.entry.EntryRules.text;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.databind.ObjectMapper;

import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.time.YearMonth;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;

@Service
@RequiredArgsConstructor
@Transactional
public class BusinessEntryService {

    private final BusinessEntryRepository entries;
    private final EntryHistoryRepository history;
    private final ObjectMapper objectMapper;

    public EntryResponse create(EntryRequest r, String adminEmail) {
        return createConfirming(r, null, adminEmail);
    }

    /** Same as create, but links the entry to the recurring cost it confirms. */
    public EntryResponse createConfirming(EntryRequest r, Long recurringCostId, String adminEmail) {
        BusinessEntry e = new BusinessEntry();
        e.setRecurringCostId(recurringCostId);
        LocalDateTime now = LocalDateTime.now();
        e.setCreatedAt(now);
        e.setCreatedBy(adminEmail);
        apply(e, r, now);
        entries.save(e);
        log(e, "CREATE", adminEmail, null);
        return respond(e);
    }

    public EntryResponse edit(Long id, EntryRequest r, String adminEmail) {
        BusinessEntry e = find(id);
        if (e.getVoidedAt() != null) throw new IllegalStateException("Voided entries cannot be edited");
        if (e.getRecurringCostId() != null && r.entryDate() != null
                && (r.type() != EntryType.COST || !countingMonthOf(r).atDay(1).equals(e.getCountingMonth()))) {
            throw new IllegalArgumentException(
                    "A confirmed monthly cost must stay a COST in its month: void it and enter a new one");
        }
        String before = snapshot(e);
        apply(e, r, LocalDateTime.now());
        log(e, "EDIT", adminEmail, before);
        return respond(e);
    }

    public EntryResponse voidEntry(Long id, String reason, String adminEmail) {
        if (reason == null || reason.isBlank()) throw new IllegalArgumentException("Void reason is required");
        BusinessEntry e = find(id);
        if (e.getVoidedAt() != null) throw new IllegalStateException("Entry is already voided");
        String before = snapshot(e);
        LocalDateTime now = LocalDateTime.now();
        e.setVoidedAt(now);
        e.setVoidedBy(adminEmail);
        e.setVoidReason(reason.trim());
        e.setUpdatedAt(now);
        log(e, "VOID", adminEmail, before);
        return respond(e);
    }

    @Transactional(readOnly = true)
    public List<EntryHistoryDto> history(Long id) {
        find(id);
        return history.findByEntryIdOrderByIdDesc(id).stream()
                .map(h -> new EntryHistoryDto(h.getChangedAt(), h.getAdminEmail(), h.getAction(), h.getPreviousValues()))
                .toList();
    }

    @Transactional(readOnly = true)
    public List<EntryResponse> list(EntryFilter f) {
        return entries.findAll().stream()
                .filter(e -> f.includeVoided() || e.getVoidedAt() == null)
                .filter(e -> f.type() == null || e.getType() == f.type())
                .filter(e -> f.category() == null || e.getCategory() == f.category())
                .filter(e -> f.from() == null || !YearMonth.from(e.getCountingMonth()).isBefore(f.from()))
                .filter(e -> f.to() == null || !YearMonth.from(e.getCountingMonth()).isAfter(f.to()))
                .filter(e -> f.supplier() == null || e.getSupplier().equalsIgnoreCase(f.supplier().trim()))
                .filter(e -> f.channel() == null || f.channel().trim().equalsIgnoreCase(e.getChannel()))
                .filter(e -> f.paidPrivately() == null || e.isPaidPrivately() == f.paidPrivately())
                .sorted(Comparator.comparing(BusinessEntry::getCountingMonth).thenComparing(BusinessEntry::getId)
                        .reversed())
                .map(e -> EntryResponse.from(e, List.of()))
                .toList();
    }

    private BusinessEntry find(Long id) {
        return entries.findById(id).orElseThrow(() -> new IllegalArgumentException("Entry not found: " + id));
    }

    private void apply(BusinessEntry e, EntryRequest r, LocalDateTime now) {
        if (r.type() == null || r.category() == null) throw new IllegalArgumentException("Type and category are required");
        if (!r.category().allowedFor(r.type())) {
            throw new IllegalArgumentException("Category " + r.category() + " is not allowed for " + r.type());
        }
        String supplier = text(r.supplier(), 200, "Supplier");
        if (supplier == null) throw new IllegalArgumentException("Supplier is required");
        if (r.entryDate() == null) throw new IllegalArgumentException("Entry date is required");
        if (r.amount() == null) throw new IllegalArgumentException("Amount is required");
        BigDecimal amount = money(r.amount(), "Amount");
        BigDecimal originalAmount = money(r.originalAmount(), "Original amount");
        if (amount.signum() < 0 && r.type() != EntryType.COST) {
            throw new IllegalArgumentException("Only costs may be negative");
        }
        if (r.vatTreatment() == null) throw new IllegalArgumentException("VAT treatment is required");
        String channel = text(r.channel(), 100, "Channel");
        checkChannel(r.category(), channel);

        String currency = text(r.originalCurrency(), 10, "Currency");
        if ((currency == null) != (originalAmount == null)) {
            throw new IllegalArgumentException("Original currency and original amount must be set together");
        }
        if (currency != null) {
            if (!currency.matches("[A-Za-z]{3}")) throw new IllegalArgumentException("Currency must be 3 letters");
            currency = currency.toUpperCase();
        }

        VatResult vat = VatCalculator.compute(amount, r.vatTreatment(), r.vatRate(), r.vatAmount());

        e.setType(r.type());
        e.setCategory(r.category());
        e.setSupplier(supplier);
        e.setDescription(text(r.description(), 500, "Description"));
        e.setNote(text(r.note(), 1000, "Note"));
        e.setEntryDate(r.entryDate());
        e.setCountingMonth(countingMonthOf(r).atDay(1));
        e.setAmount(amount);
        e.setOriginalAmount(originalAmount);
        e.setOriginalCurrency(currency);
        e.setVatTreatment(r.vatTreatment());
        e.setVatRate(vat.rate());
        e.setVatAmount(vat.vatAmount());
        e.setCountedAmount(vat.countedAmount());
        e.setChannel(channel);
        e.setCampaign(text(r.campaign(), 200, "Campaign"));
        e.setInvoiceNumber(text(r.invoiceNumber(), 100, "Invoice number"));
        e.setReceiptLocation(text(r.receiptLocation(), 500, "Receipt location"));
        e.setPaidPrivately(Boolean.TRUE.equals(r.paidPrivately()));
        e.setUpdatedAt(now);
    }

    private EntryResponse respond(BusinessEntry e) {
        List<String> warnings = new ArrayList<>();
        if (e.getVoidedAt() == null) {
            if (e.getInvoiceNumber() != null && entries.existsByIdNotAndVoidedAtIsNullAndSupplierIgnoreCaseAndInvoiceNumber(
                    e.getId(), e.getSupplier(), e.getInvoiceNumber())) {
                warnings.add("Same invoice number already entered for this supplier");
            }
            if (entries.existsByIdNotAndVoidedAtIsNullAndSupplierIgnoreCaseAndAmountAndCountingMonth(
                    e.getId(), e.getSupplier(), e.getAmount(), e.getCountingMonth())) {
                warnings.add("Same supplier, amount and month already entered");
            }
        }
        return EntryResponse.from(e, warnings);
    }

    private String snapshot(BusinessEntry e) {
        return objectMapper.writeValueAsString(EntryResponse.from(e, List.of()));
    }

    private void log(BusinessEntry e, String action, String adminEmail, String previousValues) {
        EntryHistory h = new EntryHistory();
        h.setEntryId(e.getId());
        h.setChangedAt(LocalDateTime.now());
        h.setAdminEmail(adminEmail);
        h.setAction(action);
        h.setPreviousValues(previousValues);
        history.save(h);
    }

    private static YearMonth countingMonthOf(EntryRequest r) {
        return r.countingMonth() != null ? r.countingMonth() : YearMonth.from(r.entryDate());
    }
}
