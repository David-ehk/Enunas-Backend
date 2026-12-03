package com.enunas.backend.business.entry;

import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.List;

public interface BusinessEntryRepository extends JpaRepository<BusinessEntry, Long> {

    boolean existsByIdNotAndVoidedAtIsNullAndSupplierIgnoreCaseAndInvoiceNumber(
            Long id, String supplier, String invoiceNumber);

    boolean existsByIdNotAndVoidedAtIsNullAndSupplierIgnoreCaseAndAmountAndCountingMonth(
            Long id, String supplier, BigDecimal amount, LocalDate countingMonth);

    boolean existsByRecurringCostIdAndCountingMonthAndTypeAndVoidedAtIsNull(
            Long recurringCostId, LocalDate countingMonth, EntryType type);

    @Query("select min(e.countingMonth) from BusinessEntry e where e.voidedAt is null")
    LocalDate firstCountingMonth();

    record Confirmation(Long recurringCostId, LocalDate month) {}

    /** Months already confirmed by a non-voided entry, for a whole month range. */
    @Query("""
            select new com.enunas.backend.business.entry.BusinessEntryRepository$Confirmation(
                e.recurringCostId, e.countingMonth)
            from BusinessEntry e
            where e.voidedAt is null and e.type = com.enunas.backend.business.entry.EntryType.COST
              and e.recurringCostId is not null and e.countingMonth between :from and :to""")
    List<Confirmation> confirmationsBetween(LocalDate from, LocalDate to);

    @Query("select trim(e.supplier) from BusinessEntry e where e.voidedAt is null")
    List<String> activeSuppliers();

    record EntrySum(LocalDate month, EntryType type, EntryCategory category, String supplier, BigDecimal counted) {}

    /** Counted amounts of non-voided entries, grouped; one query for a whole month range. */
    @Query("""
            select new com.enunas.backend.business.entry.BusinessEntryRepository$EntrySum(
                e.countingMonth, e.type, e.category, trim(e.supplier), sum(e.countedAmount))
            from BusinessEntry e
            where e.voidedAt is null and e.countingMonth between :from and :to
            group by e.countingMonth, e.type, e.category, trim(e.supplier)""")
    List<EntrySum> sumsBetween(LocalDate from, LocalDate to);

    @Query("""
            select coalesce(sum(e.countedAmount), 0) from BusinessEntry e
            where e.voidedAt is null and e.type = com.enunas.backend.business.entry.EntryType.COST
              and e.recurringCostId is not null and e.countingMonth = :month""")
    BigDecimal recurringCostsCounted(LocalDate month);
}
