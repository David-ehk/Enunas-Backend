package com.enunas.backend.business.recurring;

import com.enunas.backend.business.AbstractBusinessIntegrationTest;
import com.enunas.backend.business.entry.BusinessEntryService;
import com.enunas.backend.business.entry.EntryCategory;
import com.enunas.backend.business.entry.VatTreatment;
import com.enunas.backend.business.entry.dto.EntryResponse;
import com.enunas.backend.business.recurring.dto.ConfirmRequest;
import com.enunas.backend.business.recurring.dto.ExpectedItem;
import com.enunas.backend.business.recurring.dto.RecurringCostRequest;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import tools.jackson.databind.ObjectMapper;

import java.math.BigDecimal;
import java.time.YearMonth;
import java.time.ZoneId;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class RecurringCostIntegrationTest extends AbstractBusinessIntegrationTest {

    private static final String ADMIN = "admin@it.local";
    private static final YearMonth NOW = YearMonth.now(ZoneId.of("Europe/Berlin"));

    @Autowired RecurringCostService service;
    @Autowired BusinessEntryService entryService;
    @Autowired ObjectMapper objectMapper;

    private RecurringCost template(YearMonth first, YearMonth last, Boolean active) {
        return service.create(new RecurringCostRequest("Vercel", EntryCategory.SOFTWARE, new BigDecimal("20.00"),
                VatTreatment.NO_VAT, null, null, null, "plan", first, last, active), ADMIN);
    }

    private ConfirmRequest confirmReq(YearMonth m, String amount) {
        return new ConfirmRequest(m, new BigDecimal(amount), null, null, null, null);
    }

    @Test
    void monthShowsExpectedItemUntilConfirmed() {
        RecurringCost rc = template(NOW.minusMonths(1), null, null);
        List<ExpectedItem> items = service.expectedFor(NOW);
        assertThat(items).hasSize(1);
        assertThat(items.get(0).recurringCostId()).isEqualTo(rc.getId());
        assertThat(items.get(0).month()).isEqualTo(NOW);

        service.confirm(rc.getId(), confirmReq(NOW, "20.00"), ADMIN);
        assertThat(service.expectedFor(NOW)).isEmpty();
        assertThat(service.expectedFor(NOW.minusMonths(1))).hasSize(1);
    }

    @Test
    void confirmCreatesEntryWithRealAmountAndRemovesExpectedItem() {
        RecurringCost rc = template(NOW, null, null);
        EntryResponse e = service.confirm(rc.getId(), confirmReq(NOW, "23.50"), ADMIN);
        assertThat(e.amount()).isEqualByComparingTo("23.50");
        assertThat(e.recurringCostId()).isEqualTo(rc.getId());
        assertThat(e.supplier()).isEqualTo("Vercel");
        assertThat(e.countingMonth()).isEqualTo(NOW);
        assertThat(e.entryDate()).isEqualTo(NOW.atDay(1));
        assertThat(service.expectedFor(NOW)).isEmpty();
    }

    @Test
    void confirmWithZeroAmount_allowed() {
        RecurringCost rc = template(NOW, null, null);
        EntryResponse e = service.confirm(rc.getId(), confirmReq(NOW, "0.00"), ADMIN);
        assertThat(e.amount()).isEqualByComparingTo("0");
    }

    @Test
    void confirmTwice_throwsIllegalState() {
        RecurringCost rc = template(NOW, null, null);
        service.confirm(rc.getId(), confirmReq(NOW, "20.00"), ADMIN);
        assertThatThrownBy(() -> service.confirm(rc.getId(), confirmReq(NOW, "20.00"), ADMIN))
                .isInstanceOf(IllegalStateException.class);
    }

    @Test
    void voidConfirmingEntry_bringsExpectedItemBack() {
        RecurringCost rc = template(NOW, null, null);
        EntryResponse e = service.confirm(rc.getId(), confirmReq(NOW, "20.00"), ADMIN);
        entryService.voidEntry(e.id(), "wrong", ADMIN);
        assertThat(service.expectedFor(NOW)).hasSize(1);
        assertThat(service.confirm(rc.getId(), confirmReq(NOW, "21.00"), ADMIN).amount()).isEqualByComparingTo("21");
    }

    @Test
    void expectedAmountIsRoundedOnWrite() {
        RecurringCost rc = service.create(new RecurringCostRequest("Vercel", EntryCategory.SOFTWARE,
                new BigDecimal("20.005"), VatTreatment.NO_VAT, null, null, null, null, NOW, null, null), ADMIN);
        assertThat(rc.getExpectedAmount()).isEqualTo(new BigDecimal("20.01"));
    }

    @Test
    void incomeEntryCarryingRecurringIdDoesNotConfirm() {
        RecurringCost rc = template(NOW, null, null);
        entryService.createConfirming(new com.enunas.backend.business.entry.dto.EntryRequest(
                com.enunas.backend.business.entry.EntryType.INCOME, EntryCategory.GRANT, "Vercel", null, null,
                NOW.atDay(1), NOW, new BigDecimal("5.00"), null, null, VatTreatment.NO_VAT, null, null, null, null,
                null, null, false), rc.getId(), ADMIN);
        assertThat(service.expectedFor(NOW)).hasSize(1);
    }

    @Test
    void movingConfirmingEntryToAnotherMonth_isRejectedAndConfirmationStays() {
        RecurringCost rc = template(NOW.minusMonths(1), null, null);
        EntryResponse e = service.confirm(rc.getId(), confirmReq(NOW, "20.00"), ADMIN);
        assertThatThrownBy(() -> entryService.edit(e.id(), new com.enunas.backend.business.entry.dto.EntryRequest(
                com.enunas.backend.business.entry.EntryType.COST, EntryCategory.SOFTWARE, "Vercel", null, null,
                NOW.minusMonths(1).atDay(1), NOW.minusMonths(1), new BigDecimal("20.00"), null, null,
                VatTreatment.NO_VAT, null, null, null, null, null, null, false), ADMIN))
                .isInstanceOf(IllegalArgumentException.class);
        assertThat(service.expectedFor(NOW)).isEmpty();
        assertThat(service.expectedFor(NOW.minusMonths(1))).hasSize(1);
    }

    @Test
    void futureMonth_noExpectedItem() {
        RecurringCost rc = template(NOW, null, null);
        assertThat(service.expectedFor(NOW.plusMonths(1))).isEmpty();
        assertThatThrownBy(() -> service.confirm(rc.getId(), confirmReq(NOW.plusMonths(1), "20.00"), ADMIN))
                .isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void firstMonthInFuture_noExpectedItem() {
        template(NOW.plusMonths(2), null, null);
        assertThat(service.expectedFor(NOW)).isEmpty();
    }

    @Test
    void monthAfterLastMonth_noExpectedItem() {
        RecurringCost rc = template(NOW.minusMonths(5), NOW.minusMonths(3), null);
        assertThat(service.expectedFor(NOW.minusMonths(3))).hasSize(1);
        assertThat(service.expectedFor(NOW.minusMonths(2))).isEmpty();
        assertThatThrownBy(() -> service.confirm(rc.getId(), confirmReq(NOW.minusMonths(2), "20.00"), ADMIN))
                .isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void inactive_noExpectedItem() {
        RecurringCost rc = template(NOW, null, false);
        assertThat(service.expectedFor(NOW)).isEmpty();
        assertThatThrownBy(() -> service.confirm(rc.getId(), confirmReq(NOW, "20.00"), ADMIN))
                .isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void expectedAmountUsesGermanVatCountedAmount() {
        service.create(new RecurringCostRequest("Shopify", EntryCategory.SOFTWARE, new BigDecimal("119.00"),
                VatTreatment.GERMAN_VAT, new BigDecimal("19"), null, null, null, NOW, null, null), ADMIN);
        ExpectedItem i = service.expectedFor(NOW).get(0);
        assertThat(i.countedAmount()).isEqualByComparingTo("100.00");
        assertThat(i.vatAmount()).isEqualByComparingTo("19.00");
    }

    @Test
    void adsTemplateWithoutChannel_rejected() {
        assertThatThrownBy(() -> service.create(new RecurringCostRequest("Meta", EntryCategory.ADS,
                new BigDecimal("50.00"), VatTreatment.NO_VAT, null, null, null, null, NOW, null, null), ADMIN))
                .isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void updateReplacesOnlyNonNullFields() {
        RecurringCost rc = template(NOW, null, null);
        RecurringCost u = service.update(rc.getId(), new RecurringCostRequest(null, null, new BigDecimal("30.00"),
                null, null, null, null, null, null, null, false));
        assertThat(u.getExpectedAmount()).isEqualByComparingTo("30.00");
        assertThat(u.getSupplier()).isEqualTo("Vercel");
        assertThat(u.isActive()).isFalse();
    }

    @Test
    void suppliersIncludeRecurringCostSuppliers() {
        template(NOW, null, null);
        service.create(new RecurringCostRequest(" vercel ", EntryCategory.SOFTWARE, BigDecimal.TEN,
                VatTreatment.NO_VAT, null, null, null, null, NOW, null, null), ADMIN);
        assertThat(service.suppliers()).containsExactly("Vercel");
    }

    @Test
    void confirmEndpoint_returns201AndEntry() throws Exception {
        RecurringCost rc = template(NOW, null, null);
        ResponseEntity<String> r = rest.exchange("/admin/business/recurring-costs/" + rc.getId() + "/confirm",
                HttpMethod.POST, admin(Map.of("month", NOW.toString(), "amount", "22.00")), String.class);
        assertThat(r.getStatusCode()).isEqualTo(HttpStatus.CREATED);
        assertThat(objectMapper.readTree(r.getBody()).get("recurringCostId").asLong()).isEqualTo(rc.getId());

        ResponseEntity<String> again = rest.exchange("/admin/business/recurring-costs/" + rc.getId() + "/confirm",
                HttpMethod.POST, admin(Map.of("month", NOW.toString(), "amount", "22.00")), String.class);
        assertThat(again.getStatusCode()).isEqualTo(HttpStatus.CONFLICT);
    }
}
