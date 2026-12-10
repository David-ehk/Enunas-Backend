package com.enunas.backend.tax;

import com.enunas.backend.brandpartner.BrandPartner;
import com.enunas.backend.brandpartner.BrandPartnerRepository;
import com.enunas.backend.brandpartner.SellerType;
import com.enunas.backend.brandpartner.brandpayoutprofile.BrandPayoutProfile;
import com.enunas.backend.brandpartner.brandpayoutprofile.BrandPayoutProfileRepository;
import com.enunas.backend.ledger.LedgerRepository;
import com.enunas.backend.ledger.LedgerRepository.AccountingPeriodAggregate;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.mockito.junit.jupiter.MockitoSettings;
import org.mockito.quality.Strictness;

import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
@MockitoSettings(strictness = Strictness.LENIENT)
class PsttgReportServiceTest {

    // Berlin-local 2026 quarter starts as UTC (CET/CEST offsets).
    static final LocalDateTime Q1 = LocalDateTime.parse("2025-12-31T23:00:00");
    static final LocalDateTime Q2 = LocalDateTime.parse("2026-03-31T22:00:00");
    static final LocalDateTime Q3 = LocalDateTime.parse("2026-06-30T22:00:00");
    static final LocalDateTime Q4 = LocalDateTime.parse("2026-09-30T22:00:00");
    static final LocalDateTime END = LocalDateTime.parse("2026-12-31T23:00:00");

    @Mock LedgerRepository ledger;
    @Mock BrandPartnerRepository brands;
    @Mock BrandPayoutProfileRepository payouts;
    PsttgReportService service;

    @BeforeEach
    void setUp() {
        service = new PsttgReportService(ledger, brands, payouts);
        when(ledger.aggregateAccountingByBrandForPeriod(any(), any())).thenReturn(List.of());
    }

    static AccountingPeriodAggregate agg(long brand, String total, String net, String vat) {
        return agg(brand, total, net, vat, 0);
    }

    static AccountingPeriodAggregate agg(long brand, String total, String net, String vat, long paidOrders) {
        AccountingPeriodAggregate a = mock(AccountingPeriodAggregate.class);
        when(a.getBrandId()).thenReturn(brand);
        when(a.getPaidOrderCount()).thenReturn(paidOrders);
        when(a.getTotalAmount()).thenReturn(new BigDecimal(total));
        when(a.getCommissionNet()).thenReturn(new BigDecimal(net));
        when(a.getCommissionVat()).thenReturn(new BigDecimal(vat));
        return a;
    }

    void aggs(LocalDateTime s, LocalDateTime e, AccountingPeriodAggregate a) {
        when(ledger.aggregateAccountingByBrandForPeriod(eq(s), eq(e))).thenReturn(List.of(a));
    }

    void brandA(String taxId) {
        brandA(taxId, null);
    }

    void brandA(String taxId, String taxNumber) {
        BrandPartner b = BrandPartner.builder().id(1L).legalName("A GmbH").sellerType(SellerType.ENTITY)
                .taxIdentificationNumber(taxId).taxNumber(taxNumber).addressCountry("DE").build();
        when(brands.findAllById(any())).thenReturn(List.of(b));
        BrandPayoutProfile p = BrandPayoutProfile.builder().iban("DE02").bankAccountHolder("A GmbH").build();
        when(payouts.findByBrandPartner_Id(1L)).thenReturn(Optional.of(p));
    }

    @Test
    void sumsQuartersWithRefundAndSkipsBrandsWithoutSales() {
        brandA("123");
        // Q1: two paid orders. Q2: refund only (negative consideration, no sales).
        aggs(Q1, Q2, agg(1, "300.00", "30.00", "5.70", 2));
        aggs(Q2, Q3, agg(1, "-50.00", "-5.00", "-0.95"));
        // Brand 2 has only a refund in the year, no ORDER_PAYMENT: must be absent.
        aggs(Q3, Q4, agg(2, "-10.00", "-1.00", "-0.19"));

        List<PsttgReportRowDto> rows = service.report(2026);

        assertThat(rows).hasSize(1);
        PsttgReportRowDto r = rows.get(0);
        assertThat(r.q1().consideration()).isEqualByComparingTo("300.00");
        assertThat(r.q1().numberOfSales()).isEqualTo(2);
        assertThat(r.q1().feesWithheld()).isEqualByComparingTo("35.70");
        assertThat(r.q2().consideration()).isEqualByComparingTo("-50.00");
        assertThat(r.q2().numberOfSales()).isZero();
        assertThat(r.q3().consideration()).isEqualByComparingTo("0");
        assertThat(r.totalConsideration()).isEqualByComparingTo("250.00");
        assertThat(r.totalSales()).isEqualTo(2);
        assertThat(r.totalFees()).isEqualByComparingTo("29.75");
        assertThat(r.iban()).isEqualTo("DE02");
        assertThat(r.exempt()).isTrue(); // 2 sales < 30 and 250 < 2000
        assertThat(r.missingFields()).doesNotContain("taxIdentificationNumber");
    }

    @Test
    void notExemptAtThresholdsAndMissingFieldsListed() {
        brandA(null);
        aggs(Q1, Q2, agg(1, "2000.00", "0", "0", 1));

        PsttgReportRowDto r = service.report(2026).get(0);

        assertThat(r.exempt()).isFalse(); // consideration == 2000.00 is not < 2000.00
        assertThat(r.missingFields()).contains("taxIdentificationNumber");
    }

    @Test
    void csvHasHeaderAndOneRowPerBrand() {
        brandA("123");
        aggs(Q1, Q2, agg(1, "10.00", "1.00", "0.19", 1));

        String csv = com.enunas.backend.common.Csv.toCsv(PsttgReportRowDto.csvHeader(),
                service.report(2026).stream().map(PsttgReportRowDto::toCsvRow).toList());

        String[] lines = csv.split("\r\n");
        assertThat(lines).hasSize(2);
        assertThat(lines[0]).startsWith("brandId,legalName");
        assertThat(lines[1].split(",", -1)).hasSameSizeAs(lines[0].split(",", -1));
    }

    @Test
    void taxNumberAloneSatisfiesTaxIdRequirement() {
        brandA(null, "12/345/67890");
        aggs(Q1, Q2, agg(1, "10.00", "1.00", "0.19", 1));

        assertThat(service.report(2026).get(0).missingFields()).doesNotContain("taxIdentificationNumber");
    }

    @Test
    void ledgerBrandWithoutBrandPartnerStaysInReportWithMissingFields() {
        when(brands.findAllById(any())).thenReturn(List.of());
        aggs(Q1, Q2, agg(99, "10.00", "1.00", "0.19", 1));

        List<PsttgReportRowDto> rows = service.report(2026);

        assertThat(rows).hasSize(1);
        assertThat(rows.get(0).brandId()).isEqualTo(99L);
        assertThat(rows.get(0).totalSales()).isEqualTo(1);
        assertThat(rows.get(0).missingFields()).contains("legalName", "taxIdentificationNumber");
    }

    @Test
    void yearOutsideSupportedRangeIsRejected() {
        assertThatThrownBy(() -> service.report(0)).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> service.report(99_999)).isInstanceOf(IllegalArgumentException.class);
    }
}
