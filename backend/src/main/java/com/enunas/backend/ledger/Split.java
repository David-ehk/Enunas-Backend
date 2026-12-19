package com.enunas.backend.ledger;

import java.math.BigDecimal;
import java.math.RoundingMode;

/** A money amount split into commission net, commission VAT and brand payout. */
record Split(BigDecimal net, BigDecimal vat, BigDecimal payout) {

    static final Split ZERO = new Split(BigDecimal.ZERO, BigDecimal.ZERO, BigDecimal.ZERO);

    BigDecimal total() {
        return net.add(vat).add(payout);
    }

    Split plus(Split o) {
        return new Split(net.add(o.net), vat.add(o.vat), payout.add(o.payout));
    }

    Split times(BigDecimal fraction) {
        return new Split(round(net.multiply(fraction)), round(vat.multiply(fraction)),
                round(payout.multiply(fraction)));
    }

    private static BigDecimal round(BigDecimal v) {
        return v.setScale(2, RoundingMode.HALF_UP);
    }
}
