package com.enunas.backend.business.shared;

import org.junit.jupiter.api.Test;

import java.time.LocalDateTime;
import java.time.YearMonth;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class BerlinMonthsTest {

    @Test
    void parse_valid() {
        assertThat(BerlinMonths.parse("2026-02")).isEqualTo(YearMonth.of(2026, 2));
    }

    @Test
    void parse_invalid() {
        assertThatThrownBy(() -> BerlinMonths.parse("2026-13")).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> BerlinMonths.parse("x")).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> BerlinMonths.parse(null)).isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void range_inclusive_andRejectsReversed() {
        assertThat(BerlinMonths.range(YearMonth.of(2025, 11), YearMonth.of(2026, 1)))
                .containsExactly(YearMonth.of(2025, 11), YearMonth.of(2025, 12), YearMonth.of(2026, 1));
        assertThatThrownBy(() -> BerlinMonths.range(YearMonth.of(2026, 2), YearMonth.of(2026, 1)))
                .isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void utcBounds_respectDst() {
        assertThat(BerlinMonths.startUtc(YearMonth.of(2026, 4))).isEqualTo(LocalDateTime.parse("2026-03-31T22:00"));
        assertThat(BerlinMonths.startUtc(YearMonth.of(2026, 1))).isEqualTo(LocalDateTime.parse("2025-12-31T23:00"));
        assertThat(BerlinMonths.endUtc(YearMonth.of(2026, 10))).isEqualTo(LocalDateTime.parse("2026-10-31T23:00"));
    }

    @Test
    void current_isNotNull() {
        assertThat(BerlinMonths.current()).isNotNull();
    }
}
