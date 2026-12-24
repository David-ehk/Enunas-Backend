package com.enunas.backend.order;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalDateTime;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * § 355(2), § 187(1), § 188(1), § 193 BGB: the day of receipt does not count, the period ends with the
 * end of day 14 in Germany, and a Saturday, Sunday or public holiday moves it to the next working day.
 */
class OrderWithdrawalDeadlineTest {

    @ParameterizedTest(name = "delivered {0} -> {1} ({2})")
    @CsvSource({
            "2026-12-10T10:00, 2026-12-24, Christmas Eve is a working day",
            "2026-03-02T23:30, 2026-03-17, already 3 March in Berlin",
            "2026-07-01T22:30, 2026-07-16, already 2 July in Berlin",
            "2026-10-10T10:00, 2026-10-26, Saturday",
            "2026-10-11T10:00, 2026-10-26, Sunday",
            // nationwide
            "2026-12-18T10:00, 2027-01-04, New Year on a Friday",
            "2027-03-12T10:00, 2027-03-30, Good Friday to Easter Monday",
            "2028-04-17T10:00, 2028-05-02, Labour Day",
            "2027-04-22T10:00, 2027-05-07, Ascension",
            "2027-05-03T10:00, 2027-05-18, Whit Monday",
            "2028-09-19T10:00, 2028-10-04, German Unity Day",
            "2026-12-11T10:00, 2026-12-28, Christmas and a weekend",
            "2028-12-12T10:00, 2028-12-27, second day of Christmas",
            // only in some states or cities: counted for everybody, in the customer's favour
            "2026-12-23T10:00, 2027-01-07, Epiphany",
            "2027-02-22T10:00, 2027-03-09, Women's Day",
            "2027-05-13T10:00, 2027-05-28, Corpus Christi",
            "2028-07-25T10:00, 2028-08-09, Augsburg Peace Festival",
            "2028-08-01T10:00, 2028-08-16, Assumption",
            "2027-09-06T10:00, 2027-09-21, Children's Day",
            "2028-10-17T10:00, 2028-11-02, Reformation Day and All Saints",
            "2026-11-04T10:00, 2026-11-19, Repentance Day",
    })
    void endsOnDay14_orTheNextWorkingDay(LocalDateTime deliveredAtUtc, LocalDate lastDay, String why) {
        assertThat(delivered(deliveredAtUtc).withdrawalDeadline()).as(why).isEqualTo(lastDay);
    }

    @ParameterizedTest
    @CsvSource({
            "2026-12-10T10:00, 2026-12-24T22:59:59Z, 2026-12-24T23:00:00Z", // winter time
            "2026-07-01T10:00, 2026-07-15T21:59:59Z, 2026-07-15T22:00:00Z", // summer time
    })
    void isOverAtMidnightInBerlin(LocalDateTime deliveredAtUtc, Instant lastMoment, Instant over) {
        Order order = delivered(deliveredAtUtc);
        assertThat(order.isWithdrawalPeriodOver(lastMoment)).isFalse();
        assertThat(order.isWithdrawalPeriodOver(over)).isTrue();
    }

    @Test
    void beforeDelivery_thePeriodHasNotStarted() {
        assertThat(delivered(null).withdrawalDeadline()).isNull();
        assertThat(delivered(null).isWithdrawalPeriodOver(Instant.parse("2099-01-01T00:00:00Z"))).isFalse();
    }

    private static Order delivered(LocalDateTime atUtc) {
        return Order.builder().deliveredAt(atUtc).build();
    }
}
