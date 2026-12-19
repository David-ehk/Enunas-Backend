package com.enunas.backend.business.shared;

import java.time.LocalDateTime;
import java.time.YearMonth;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.time.format.DateTimeParseException;
import java.util.ArrayList;
import java.util.List;

/** Europe/Berlin calendar months and their UTC bounds (ledger timestamps are UTC). */
public final class BerlinMonths {

    public static final ZoneId BERLIN = ZoneId.of("Europe/Berlin");

    private BerlinMonths() {}

    public static YearMonth parse(String yyyyMm) {
        if (yyyyMm == null) throw new IllegalArgumentException("Month must be YYYY-MM");
        try {
            return YearMonth.parse(yyyyMm);
        } catch (DateTimeParseException e) {
            throw new IllegalArgumentException("Month must be YYYY-MM: " + yyyyMm);
        }
    }

    public static YearMonth current() {
        return YearMonth.now(BERLIN);
    }

    public static List<YearMonth> range(YearMonth from, YearMonth to) {
        if (from.isAfter(to)) throw new IllegalArgumentException("from must not be after to");
        List<YearMonth> months = new ArrayList<>();
        for (YearMonth m = from; !m.isAfter(to); m = m.plusMonths(1)) months.add(m);
        return months;
    }

    public static LocalDateTime startUtc(YearMonth m) {
        return m.atDay(1).atStartOfDay(BERLIN).withZoneSameInstant(ZoneOffset.UTC).toLocalDateTime();
    }

    /** Exclusive end: start of the next Berlin month. */
    public static LocalDateTime endUtc(YearMonth m) {
        return startUtc(m.plusMonths(1));
    }
}
