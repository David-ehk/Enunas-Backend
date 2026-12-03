package com.enunas.backend.business.entry;

import com.enunas.backend.business.AbstractBusinessIntegrationTest;
import com.enunas.backend.business.entry.dto.EntryHistoryDto;
import com.enunas.backend.business.entry.dto.EntryRequest;
import com.enunas.backend.business.entry.dto.EntryResponse;
import com.enunas.backend.business.recurring.RecurringCostService;
import com.enunas.backend.business.recurring.dto.ConfirmRequest;
import com.enunas.backend.business.recurring.dto.RecurringCostRequest;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.YearMonth;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class BusinessEntryServiceIntegrationTest extends AbstractBusinessIntegrationTest {

    private static final String ADMIN = "admin@it.local";

    @Autowired BusinessEntryService service;
    @Autowired RecurringCostService recurringCosts;
    @Autowired tools.jackson.databind.ObjectMapper objectMapper;

    private static EntryRequest req(EntryType type, EntryCategory cat, String supplier, String amount,
                                    VatTreatment vat, String vatRate, String channel, String invoice,
                                    LocalDate date, YearMonth countingMonth) {
        return new EntryRequest(type, cat, supplier, "desc", null, date, countingMonth, new BigDecimal(amount),
                null, null, vat, vatRate == null ? null : new BigDecimal(vatRate), null, channel, null,
                invoice, null, false);
    }

    private static EntryRequest cost(EntryCategory cat, String amount, String channel) {
        return req(EntryType.COST, cat, "Acme", amount, VatTreatment.NO_VAT, null, channel, null,
                LocalDate.of(2026, 5, 10), null);
    }

    @Test
    void createLaptopWithGermanVat_storesVatAndCounted() {
        EntryResponse r = service.create(req(EntryType.COST, EntryCategory.EQUIPMENT, "Apple", "119.00",
                VatTreatment.GERMAN_VAT, "19", null, null, LocalDate.of(2026, 5, 10), null), ADMIN);

        assertThat(r.vatAmount()).isEqualByComparingTo("19.00");
        assertThat(r.countedAmount()).isEqualByComparingTo("100.00");
        assertThat(r.countingMonth()).isEqualTo(YearMonth.of(2026, 5));
        assertThat(r.createdBy()).isEqualTo(ADMIN);
    }

    @Test
    void countingMonthOverride_isKept() {
        EntryResponse r = service.create(req(EntryType.COST, EntryCategory.SOFTWARE, "Acme", "10.00",
                VatTreatment.NO_VAT, null, null, null, LocalDate.of(2026, 5, 10), YearMonth.of(2026, 4)), ADMIN);
        assertThat(r.countingMonth()).isEqualTo(YearMonth.of(2026, 4));
    }

    @Test
    void adsWithoutChannel_rejected() {
        assertThatThrownBy(() -> service.create(cost(EntryCategory.ADS, "10.00", null), ADMIN))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> service.create(cost(EntryCategory.CREATORS, "10.00", "  "), ADMIN))
                .isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void hostingWithChannel_rejected() {
        assertThatThrownBy(() -> service.create(cost(EntryCategory.HOSTING, "10.00", "Meta"), ADMIN))
                .isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void editAdsToHostingWhileChannelSet_rejected() {
        EntryResponse ads = service.create(cost(EntryCategory.ADS, "10.00", "Meta"), ADMIN);
        assertThatThrownBy(() -> service.edit(ads.id(), cost(EntryCategory.HOSTING, "10.00", "Meta"), ADMIN))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> service.edit(ads.id(), cost(EntryCategory.ADS, "10.00", ""), ADMIN))
                .isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void incomeCategoryOnCost_rejected() {
        assertThatThrownBy(() -> service.create(cost(EntryCategory.GRANT, "10.00", null), ADMIN))
                .isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void negativeCostCredit_allowed() {
        EntryResponse r = service.create(cost(EntryCategory.SOFTWARE, "-10.00", null), ADMIN);
        assertThat(r.countedAmount()).isEqualByComparingTo("-10.00");
    }

    @Test
    void negativeIncome_rejected() {
        EntryRequest income = req(EntryType.INCOME, EntryCategory.GRANT, "Fund", "-5.00", VatTreatment.NO_VAT,
                null, null, null, LocalDate.of(2026, 5, 10), null);
        assertThatThrownBy(() -> service.create(income, ADMIN)).isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void edit_writesHistoryWithPreviousValues() {
        EntryResponse r = service.create(cost(EntryCategory.SOFTWARE, "10.00", null), ADMIN);
        service.edit(r.id(), cost(EntryCategory.SOFTWARE, "25.00", null), ADMIN);

        List<EntryHistoryDto> h = service.history(r.id());
        assertThat(h).hasSize(2);
        assertThat(h.get(0).action()).isEqualTo("EDIT");
        assertThat(h.get(0).adminEmail()).isEqualTo(ADMIN);
        assertThat(new BigDecimal(objectMapper.readTree(h.get(0).previousValues()).get("amount").asText()))
                .isEqualByComparingTo("10.00");
        assertThat(h.get(1).action()).isEqualTo("CREATE");
        assertThat(h.get(1).previousValues()).isNull();
    }

    @Test
    void void_marksEntryAndWritesHistory() {
        EntryResponse r = service.create(cost(EntryCategory.SOFTWARE, "10.00", null), ADMIN);
        EntryResponse v = service.voidEntry(r.id(), "typo", ADMIN);

        assertThat(v.voidedAt()).isNotNull();
        assertThat(v.voidedBy()).isEqualTo(ADMIN);
        assertThat(v.voidReason()).isEqualTo("typo");
        assertThat(service.history(r.id()).get(0).action()).isEqualTo("VOID");
    }

    @Test
    void voidRequiresReason() {
        EntryResponse r = service.create(cost(EntryCategory.SOFTWARE, "10.00", null), ADMIN);
        assertThatThrownBy(() -> service.voidEntry(r.id(), " ", ADMIN)).isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void editVoided_throwsIllegalState() {
        EntryResponse r = service.create(cost(EntryCategory.SOFTWARE, "10.00", null), ADMIN);
        service.voidEntry(r.id(), "typo", ADMIN);
        assertThatThrownBy(() -> service.edit(r.id(), cost(EntryCategory.SOFTWARE, "11.00", null), ADMIN))
                .isInstanceOf(IllegalStateException.class);
    }

    @Test
    void voidTwice_throwsIllegalState() {
        EntryResponse r = service.create(cost(EntryCategory.SOFTWARE, "10.00", null), ADMIN);
        service.voidEntry(r.id(), "typo", ADMIN);
        assertThatThrownBy(() -> service.voidEntry(r.id(), "again", ADMIN)).isInstanceOf(IllegalStateException.class);
    }

    @Test
    void sameInvoiceSameSupplier_warnsButSaves() {
        service.create(req(EntryType.COST, EntryCategory.SOFTWARE, "Acme", "10.00", VatTreatment.NO_VAT, null,
                null, "INV-1", LocalDate.of(2026, 5, 10), null), ADMIN);
        EntryResponse second = service.create(req(EntryType.COST, EntryCategory.SOFTWARE, "ACME", "99.00",
                VatTreatment.NO_VAT, null, null, "INV-1", LocalDate.of(2026, 6, 10), null), ADMIN);

        assertThat(second.id()).isNotNull();
        assertThat(second.duplicateWarnings()).containsExactly("Same invoice number already entered for this supplier");
    }

    @Test
    void sameSupplierAmountMonth_warns() {
        service.create(cost(EntryCategory.SOFTWARE, "10.00", null), ADMIN);
        EntryResponse second = service.create(req(EntryType.COST, EntryCategory.HOSTING, "acme", "10.00",
                VatTreatment.NO_VAT, null, null, null, LocalDate.of(2026, 5, 20), null), ADMIN);

        assertThat(second.duplicateWarnings()).containsExactly("Same supplier, amount and month already entered");
    }

    @Test
    void amountIsRoundedOnWrite_andDuplicateCheckUsesRoundedValue() {
        EntryResponse a = service.create(cost(EntryCategory.SOFTWARE, "10.005", null), ADMIN);
        assertThat(a.amount()).isEqualTo(new BigDecimal("10.01"));
        assertThat(jdbc.queryForObject("SELECT amount FROM business_entries WHERE id = ?", BigDecimal.class, a.id()))
                .isEqualTo(new BigDecimal("10.01"));
        EntryResponse b = service.create(cost(EntryCategory.SOFTWARE, "10.01", null), ADMIN);
        assertThat(b.duplicateWarnings()).containsExactly("Same supplier, amount and month already entered");
    }

    @Test
    void oversizedAmountOrText_isIllegalArgument() {
        assertThatThrownBy(() -> service.create(cost(EntryCategory.SOFTWARE, "10000000000", null), ADMIN))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> service.create(req(EntryType.COST, EntryCategory.SOFTWARE, "x".repeat(201), "1",
                VatTreatment.NO_VAT, null, null, null, LocalDate.of(2026, 5, 10), null), ADMIN))
                .isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void voidedEntry_doesNotTriggerWarning() {
        EntryResponse first = service.create(cost(EntryCategory.SOFTWARE, "10.00", null), ADMIN);
        service.voidEntry(first.id(), "typo", ADMIN);
        EntryResponse second = service.create(cost(EntryCategory.SOFTWARE, "10.00", null), ADMIN);

        assertThat(second.duplicateWarnings()).isEmpty();
    }

    private static EntryRequest withOriginal(String amount, String currency) {
        return new EntryRequest(EntryType.COST, EntryCategory.SOFTWARE, "Acme", null, null,
                LocalDate.of(2026, 5, 10), null, new BigDecimal("10.00"),
                amount == null ? null : new BigDecimal(amount), currency, VatTreatment.NO_VAT, null, null, null,
                null, null, null, false);
    }

    @Test
    void originalCurrencyAndAmount_mustComeTogetherAndBeThreeLetters() {
        assertThatThrownBy(() -> service.create(withOriginal("12.00", null), ADMIN))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> service.create(withOriginal(null, "USD"), ADMIN))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> service.create(withOriginal("12.00", "US"), ADMIN))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> service.create(withOriginal("12.00", "U$D"), ADMIN))
                .isInstanceOf(IllegalArgumentException.class);
        assertThat(service.create(withOriginal("12.00", "usd"), ADMIN).originalCurrency()).isEqualTo("USD");
    }

    @Test
    void editWithUnchangedValues_doesNotWarnAboutItself() {
        EntryResponse r = service.create(cost(EntryCategory.SOFTWARE, "10.00", null), ADMIN);
        assertThat(service.edit(r.id(), cost(EntryCategory.SOFTWARE, "10.00", null), ADMIN).duplicateWarnings())
                .isEmpty();
    }

    private EntryResponse confirmedCost(YearMonth month) {
        var rc = recurringCosts.create(new RecurringCostRequest("Vercel", EntryCategory.SOFTWARE,
                new BigDecimal("20.00"), VatTreatment.NO_VAT, null, null, null, "plan", month, null, null), ADMIN);
        return recurringCosts.confirm(rc.getId(), new ConfirmRequest(month, new BigDecimal("20.00"), null, null,
                null, null), ADMIN);
    }

    private static EntryRequest confirmedEdit(EntryType type, EntryCategory cat, String amount, String note,
                                              YearMonth month) {
        return new EntryRequest(type, cat, "Vercel", "desc", note, month.atDay(5), month, new BigDecimal(amount),
                null, null, VatTreatment.NO_VAT, null, null, null, null, null, null, false);
    }

    @Test
    void editConfirmingEntryToIncome_rejected() {
        YearMonth m = YearMonth.of(2026, 5);
        EntryResponse e = confirmedCost(m);
        assertThatThrownBy(() -> service.edit(e.id(),
                confirmedEdit(EntryType.INCOME, EntryCategory.GRANT, "20.00", null, m), ADMIN))
                .isInstanceOf(IllegalArgumentException.class).hasMessageContaining("must stay a COST");
    }

    @Test
    void editConfirmingEntryCountingMonth_rejected() {
        YearMonth m = YearMonth.of(2026, 5);
        EntryResponse e = confirmedCost(m);
        assertThatThrownBy(() -> service.edit(e.id(),
                confirmedEdit(EntryType.COST, EntryCategory.SOFTWARE, "20.00", null, m.plusMonths(1)), ADMIN))
                .isInstanceOf(IllegalArgumentException.class).hasMessageContaining("must stay a COST");
    }

    @Test
    void editConfirmingEntryOtherFields_allowed() {
        YearMonth m = YearMonth.of(2026, 5);
        EntryResponse e = confirmedCost(m);
        EntryResponse r = service.edit(e.id(),
                confirmedEdit(EntryType.COST, EntryCategory.SOFTWARE, "23.50", "real invoice", m), ADMIN);
        assertThat(r.amount()).isEqualByComparingTo("23.50");
        assertThat(r.note()).isEqualTo("real invoice");
    }

    @Test
    void editToMatchAnotherEntry_warns() {
        service.create(cost(EntryCategory.SOFTWARE, "10.00", null), ADMIN);
        EntryResponse other = service.create(cost(EntryCategory.SOFTWARE, "20.00", null), ADMIN);
        assertThat(service.edit(other.id(), cost(EntryCategory.SOFTWARE, "10.00", null), ADMIN).duplicateWarnings())
                .containsExactly("Same supplier, amount and month already entered");
    }
}
