package com.enunas.backend.business.entry;

import java.math.BigDecimal;
import java.math.RoundingMode;

public final class VatCalculator {

    private static final BigDecimal HUNDRED = BigDecimal.valueOf(100);

    private VatCalculator() {}

    /** ratePercent: 19 means 19%. vatOverride only for GERMAN_VAT / VAT_NOT_DEDUCTIBLE. */
    public static VatResult compute(BigDecimal amount, VatTreatment t, BigDecimal ratePercent, BigDecimal vatOverride) {
        amount = amount.setScale(2, RoundingMode.HALF_UP);
        if (t == VatTreatment.NO_VAT) {
            if (vatOverride != null) throw new IllegalArgumentException("VAT override not allowed for " + t);
            return new VatResult(BigDecimal.ZERO.setScale(2), BigDecimal.ZERO.setScale(2), amount);
        }
        if (ratePercent == null || ratePercent.signum() < 0 || ratePercent.compareTo(HUNDRED) > 0) {
            throw new IllegalArgumentException("VAT rate must be between 0 and 100");
        }
        BigDecimal rate = ratePercent.setScale(2, RoundingMode.HALF_UP);
        if (t == VatTreatment.REVERSE_CHARGE) {
            if (vatOverride != null) throw new IllegalArgumentException("VAT override not allowed for " + t);
            return new VatResult(rate, amount.multiply(rate).divide(HUNDRED, 2, RoundingMode.HALF_UP), amount);
        }
        BigDecimal vat;
        if (vatOverride != null) {
            vat = vatOverride.setScale(2, RoundingMode.HALF_UP);
            if ((vat.signum() != 0 && vat.signum() != amount.signum()) || vat.abs().compareTo(amount.abs()) > 0) {
                throw new IllegalArgumentException("VAT override must be zero or have the sign of the amount, and not exceed it");
            }
        } else {
            BigDecimal net = amount.divide(BigDecimal.ONE.add(rate.divide(HUNDRED)), 10, RoundingMode.HALF_UP);
            vat = amount.subtract(net).setScale(2, RoundingMode.HALF_UP);
        }
        return new VatResult(rate, vat, t == VatTreatment.GERMAN_VAT ? amount.subtract(vat) : amount);
    }
}
