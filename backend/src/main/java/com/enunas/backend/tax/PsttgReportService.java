package com.enunas.backend.tax;

import com.enunas.backend.brandpartner.BrandPartner;
import com.enunas.backend.brandpartner.BrandPartnerRepository;
import com.enunas.backend.brandpartner.brandpayoutprofile.BrandPayoutProfile;
import com.enunas.backend.brandpartner.brandpayoutprofile.BrandPayoutProfileRepository;
import com.enunas.backend.ledger.LedgerRepository;
import com.enunas.backend.ledger.LedgerRepository.AccountingPeriodAggregate;
import com.enunas.backend.tax.PsttgReportRowDto.Quarter;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.function.Function;
import java.util.stream.Collectors;

/**
 * PStTG (Plattformen-Steuertransparenzgesetz) annual report data: one row per brand with at least
 * one paid order in the year, money per Berlin-local quarter taken from the ledger so it matches
 * payouts and the settlement report. Official XML format / BZSt upload are out of scope.
 *
 * Assumptions (tax adviser to confirm):
 *  - consideration = ledger totalAmount per quarter (payments + shipping paid to the brand, minus
 *    refunds booked in that quarter), i.e. it includes shipping paid to the brand.
 *  - one paid order per brand counts as one relevant activity (numberOfSales), however many items.
 *  - feesWithheld = commission net + commission VAT (negative on refunds, so quarters net out).
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class PsttgReportService {

    private static final ZoneId BERLIN = ZoneId.of("Europe/Berlin");
    private static final BigDecimal EXEMPT_CONSIDERATION_LIMIT = new BigDecimal("2000.00");
    private static final int EXEMPT_SALES_LIMIT = 30;
    private static final int MIN_YEAR = 2000;
    private static final int MAX_YEAR = 2100;

    private final LedgerRepository ledgerRepository;
    private final BrandPartnerRepository brandPartnerRepository;
    private final BrandPayoutProfileRepository payoutProfileRepository;

    @Transactional(readOnly = true)
    public List<PsttgReportRowDto> report(int year) {
        if (year < MIN_YEAR || year > MAX_YEAR) {
            throw new IllegalArgumentException("year must be between " + MIN_YEAR + " and " + MAX_YEAR);
        }
        Map<Long, Quarter[]> byBrand = new TreeMap<>();
        for (int q = 0; q < 4; q++) {
            LocalDateTime start = utc(LocalDate.of(year, 3 * q + 1, 1));
            LocalDateTime end = utc(LocalDate.of(year, 3 * q + 1, 1).plusMonths(3));
            for (AccountingPeriodAggregate a : ledgerRepository.aggregateAccountingByBrandForPeriod(start, end)) {
                byBrand.computeIfAbsent(a.getBrandId(), k -> emptyQuarters())[q] = new Quarter(
                        a.getTotalAmount(), a.getPaidOrderCount(),
                        a.getCommissionNet().add(a.getCommissionVat()));
            }
        }
        Map<Long, BrandPartner> brands = brandPartnerRepository.findAllById(byBrand.keySet()).stream()
                .collect(Collectors.toMap(BrandPartner::getId, Function.identity()));
        List<PsttgReportRowDto> rows = new ArrayList<>();
        byBrand.forEach((brandId, qs) -> {
            if (Arrays.stream(qs).mapToLong(Quarter::numberOfSales).sum() == 0) return;
            BrandPartner b = brands.get(brandId);
            if (b == null) {
                // Tax report must stay complete: keep the row, every identity field shows as missing.
                log.error("PSTG_LEDGER_BRAND_MISSING brandId={} year={}", brandId, year);
                b = BrandPartner.builder().id(brandId).build();
            }
            rows.add(toRow(b, qs));
        });
        return rows;
    }

    private static Quarter[] emptyQuarters() {
        Quarter[] qs = new Quarter[4];
        Arrays.fill(qs, new Quarter(BigDecimal.ZERO, 0, BigDecimal.ZERO));
        return qs;
    }

    private static LocalDateTime utc(LocalDate berlinDate) {
        return berlinDate.atStartOfDay(BERLIN).withZoneSameInstant(ZoneOffset.UTC).toLocalDateTime();
    }

    private PsttgReportRowDto toRow(BrandPartner b, Quarter[] qs) {
        BrandPayoutProfile payout = payoutProfileRepository.findByBrandPartner_Id(b.getId()).orElse(null);
        String iban = payout != null ? payout.getIban() : null;
        BigDecimal consideration = BigDecimal.ZERO;
        BigDecimal fees = BigDecimal.ZERO;
        long sales = 0;
        for (Quarter q : qs) {
            consideration = consideration.add(q.consideration());
            fees = fees.add(q.feesWithheld());
            sales += q.numberOfSales();
        }
        boolean exempt = sales < EXEMPT_SALES_LIMIT && consideration.compareTo(EXEMPT_CONSIDERATION_LIMIT) < 0;

        List<String> missing = b.missingSellerIdentity();
        if (iban == null || iban.isBlank()) missing.add("iban");

        return new PsttgReportRowDto(b.getId(), b.getLegalName(), b.getSellerType(),
                b.getAddressStreet(), b.getAddressPostalCode(), b.getAddressCity(), b.getAddressCountry(),
                b.getCountry(), b.getTaxIdentificationNumber(), b.getTaxNumber(), b.getVatId(),
                b.getBusinessRegistrationNumber(), b.getDateOfBirth(),
                iban, payout != null ? payout.getBankAccountHolder() : null,
                qs[0], qs[1], qs[2], qs[3], consideration, sales, fees, exempt, missing);
    }
}
