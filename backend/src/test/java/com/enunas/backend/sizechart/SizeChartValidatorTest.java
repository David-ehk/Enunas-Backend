package com.enunas.backend.sizechart;

import com.enunas.backend.sizechart.dto.SizeChartRowDto;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

class SizeChartValidatorTest {

    private static BigDecimal n(Integer v) {
        return v == null ? null : BigDecimal.valueOf(v);
    }

    private static SizeChartRowDto row(String size, Integer chestMin, Integer chestMax, Integer waist) {
        return new SizeChartRowDto(size, null, n(chestMin), n(chestMax), n(waist), n(waist),
                null, null, null, null, null);
    }

    private static List<String> top(SizeChartRowDto... rows) {
        return SizeChartValidator.validate(GarmentKind.TOP, List.of(rows));
    }

    @Test
    void validChart_hasNoReasons() {
        assertThat(top(row("M", 96, 103, null))).isEmpty();
    }

    @Test
    void rowCount_isOneToFifteen() {
        assertThat(SizeChartValidator.validate(GarmentKind.TOP, List.of())).isNotEmpty();
        List<SizeChartRowDto> rows = new ArrayList<>();
        for (int i = 0; i < 15; i++) rows.add(row("S" + i, 90, 95, null));
        assertThat(SizeChartValidator.validate(GarmentKind.TOP, rows)).isEmpty();
        rows.add(row("S15", 90, 95, null));
        assertThat(SizeChartValidator.validate(GarmentKind.TOP, rows)).isNotEmpty();
    }

    @Test
    void minAboveMax_andOutOfRange_areRejected() {
        assertThat(top(row("M", 100, 90, null))).singleElement().asString().contains("M", "chest");
        assertThat(top(row("M", 19, 90, null))).isNotEmpty();
        assertThat(top(row("M", 96, 960, null))).isNotEmpty();
        assertThat(top(row("M", 20, 250, null))).isEmpty();
    }

    @Test
    void kindDecidesTheRequiredMeasurement() {
        assertThat(top(row("M", null, null, 80))).isNotEmpty();
        assertThat(SizeChartValidator.validate(GarmentKind.BOTTOM, List.of(row("M", 96, 103, null)))).isNotEmpty();
        assertThat(SizeChartValidator.validate(GarmentKind.BOTTOM, List.of(row("M", null, null, 80)))).isEmpty();
        assertThat(SizeChartValidator.validate(null, List.of(row("M", null, null, 80)))).isEmpty();
    }

    @Test
    void sizeIsRequiredAndUnique() {
        assertThat(top(row(" ", 96, 103, null))).isNotEmpty();
        assertThat(top(row("M", 96, 103, null), row(" m ", 96, 103, null))).isNotEmpty();
    }

    @Test
    void oneSidedPairIsAllowed() {
        assertThat(top(row("M", 96, null, null))).isEmpty();
    }
}
