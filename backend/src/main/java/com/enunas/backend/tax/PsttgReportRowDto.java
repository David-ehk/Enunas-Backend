package com.enunas.backend.tax;

import com.enunas.backend.brandpartner.SellerType;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;

/** One PStTG report row per brand for a calendar year (Berlin quarters). */
public record PsttgReportRowDto(
        Long brandId, String legalName, SellerType sellerType,
        String addressStreet, String addressPostalCode, String addressCity, String addressCountry,
        String country, String taxIdentificationNumber, String taxNumber, String vatId,
        String businessRegistrationNumber, LocalDate dateOfBirth,
        String iban, String bankAccountHolder,
        Quarter q1, Quarter q2, Quarter q3, Quarter q4,
        BigDecimal totalConsideration, long totalSales, BigDecimal totalFees,
        boolean exempt, List<String> missingFields) {

    public record Quarter(BigDecimal consideration, long numberOfSales, BigDecimal feesWithheld) {}

    public static List<String> csvHeader() {
        List<String> h = new ArrayList<>(List.of("brandId", "legalName", "sellerType", "addressStreet",
                "addressPostalCode", "addressCity", "addressCountry", "country", "taxIdentificationNumber",
                "taxNumber", "vatId", "businessRegistrationNumber", "dateOfBirth", "iban", "bankAccountHolder"));
        for (int q = 1; q <= 4; q++) {
            h.add("q" + q + "Consideration");
            h.add("q" + q + "NumberOfSales");
            h.add("q" + q + "FeesWithheld");
        }
        h.addAll(List.of("totalConsideration", "totalSales", "totalFees", "exempt", "missingFields"));
        return h;
    }

    public List<String> toCsvRow() {
        List<String> r = new ArrayList<>();
        for (Object o : new Object[]{brandId, legalName, sellerType, addressStreet, addressPostalCode,
                addressCity, addressCountry, country, taxIdentificationNumber, taxNumber, vatId,
                businessRegistrationNumber, dateOfBirth, iban, bankAccountHolder}) {
            r.add(o == null ? "" : o.toString());
        }
        for (Quarter q : List.of(q1, q2, q3, q4)) {
            r.add(q.consideration().toPlainString());
            r.add(String.valueOf(q.numberOfSales()));
            r.add(q.feesWithheld().toPlainString());
        }
        r.addAll(List.of(totalConsideration.toPlainString(), String.valueOf(totalSales),
                totalFees.toPlainString(), String.valueOf(exempt), String.join(";", missingFields)));
        return r;
    }
}
