package com.enunas.backend.order;

import java.time.DayOfWeek;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.Month;
import java.time.MonthDay;
import java.time.ZoneOffset;
import java.time.temporal.ChronoUnit;
import java.util.Set;

import static com.enunas.backend.business.shared.BerlinMonths.BERLIN;

/**
 * The 14-day withdrawal period (§ 355(2) BGB): the day of receipt does not count (§ 187(1)), it ends
 * with the end of day 14 (§ 188(1)), and a Saturday, Sunday or public holiday moves the end to the next
 * working day (§ 193).
 *
 * <p>§ 193 means the holidays at the place of the declaration, which differ between the German states and
 * are disputed for an online form. A day that is a public holiday anywhere in Germany therefore counts
 * for everybody: the period can only become longer than the law asks, never shorter.
 */
final class WithdrawalPeriod {

    private static final int DAYS = 14;

    private static final Set<MonthDay> FIXED_HOLIDAYS = Set.of(
            MonthDay.of(1, 1),   // Neujahr
            MonthDay.of(1, 6),   // Heilige Drei Könige: BW, BY, ST
            MonthDay.of(3, 8),   // Frauentag: BE, MV
            MonthDay.of(5, 1),   // Tag der Arbeit
            MonthDay.of(8, 8),   // Friedensfest: Augsburg
            MonthDay.of(8, 15),  // Mariä Himmelfahrt: SL, parts of BY
            MonthDay.of(9, 20),  // Weltkindertag: TH
            MonthDay.of(10, 3),  // Tag der Deutschen Einheit
            MonthDay.of(10, 31), // Reformationstag: BB, HB, HH, MV, NI, SN, ST, SH, TH
            MonthDay.of(11, 1),  // Allerheiligen: BW, BY, NW, RP, SL
            MonthDay.of(12, 25),
            MonthDay.of(12, 26));

    /** Karfreitag, Ostermontag, Himmelfahrt, Pfingstmontag, Fronleichnam (BW, BY, HE, NW, RP, SL). */
    private static final Set<Long> HOLIDAYS_AFTER_EASTER = Set.of(-2L, 1L, 39L, 50L, 60L);

    private WithdrawalPeriod() {}

    /** @param deliveredAtUtc stored time of delivery, UTC like every timestamp here */
    static LocalDate lastDay(LocalDateTime deliveredAtUtc) {
        LocalDate day = deliveredAtUtc.atOffset(ZoneOffset.UTC).atZoneSameInstant(BERLIN).toLocalDate().plusDays(DAYS);
        while (!isWorkingDay(day)) day = day.plusDays(1);
        return day;
    }

    private static boolean isWorkingDay(LocalDate day) {
        return day.getDayOfWeek() != DayOfWeek.SATURDAY && day.getDayOfWeek() != DayOfWeek.SUNDAY
                && !FIXED_HOLIDAYS.contains(MonthDay.from(day))
                && !HOLIDAYS_AFTER_EASTER.contains(ChronoUnit.DAYS.between(easterSunday(day.getYear()), day))
                && !isRepentanceDay(day);
    }

    /** Buß- und Bettag (SN): the Wednesday before 23 November. */
    private static boolean isRepentanceDay(LocalDate day) {
        return day.getMonth() == Month.NOVEMBER && day.getDayOfWeek() == DayOfWeek.WEDNESDAY
                && day.getDayOfMonth() >= 16 && day.getDayOfMonth() <= 22;
    }

    /** Gregorian computus (Meeus/Jones/Butcher). */
    private static LocalDate easterSunday(int year) {
        int a = year % 19, b = year / 100, c = year % 100;
        int h = (19 * a + b - b / 4 - (b - (b + 8) / 25 + 1) / 3 + 15) % 30;
        int l = (32 + 2 * (b % 4) + 2 * (c / 4) - h - c % 4) % 7;
        int m = (a + 11 * h + 22 * l) / 451;
        int n = h + l - 7 * m + 114;
        return LocalDate.of(year, n / 31, n % 31 + 1);
    }
}
