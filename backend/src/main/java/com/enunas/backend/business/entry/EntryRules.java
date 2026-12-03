package com.enunas.backend.business.entry;

import java.math.BigDecimal;
import java.math.RoundingMode;

/** Input rules shared by entries and recurring costs; violations are IllegalArgumentException (HTTP 400). */
public final class EntryRules {

    private static final BigDecimal LIMIT = BigDecimal.TEN.pow(10); // NUMERIC(12,2)

    private EntryRules() {}

    /** Rounds to cents and rejects values that do not fit NUMERIC(12,2); null stays null. */
    public static BigDecimal money(BigDecimal v, String field) {
        if (v == null) return null;
        BigDecimal r = v.setScale(2, RoundingMode.HALF_UP);
        if (r.abs().compareTo(LIMIT) >= 0) throw new IllegalArgumentException(field + " is too large");
        return r;
    }

    /** Trims; blank becomes null; rejects text longer than max. */
    public static String text(String value, int max, String field) {
        String t = value == null || value.isBlank() ? null : value.trim();
        if (t != null && t.length() > max) {
            throw new IllegalArgumentException(field + " must be at most " + max + " characters");
        }
        return t;
    }

    public static void checkChannel(EntryCategory category, String channel) {
        boolean channelCategory = category == EntryCategory.ADS || category == EntryCategory.CREATORS;
        if (channelCategory && channel == null) throw new IllegalArgumentException("Channel is required for " + category);
        if (!channelCategory && channel != null) {
            throw new IllegalArgumentException("Channel is only allowed for ADS and CREATORS");
        }
    }
}
