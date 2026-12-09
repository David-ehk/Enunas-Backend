package com.enunas.backend.sizechart.dto;

import com.enunas.backend.sizechart.GarmentKind;
import com.enunas.backend.sizechart.MeasurementType;
import com.enunas.backend.sizechart.SizeChartGender;
import com.enunas.backend.validation.NoHtml;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;

import java.util.List;

/** Body of both create and update (an update replaces everything). Rows are checked by SizeChartValidator. */
public record SizeChartRequestDto(
        @NotBlank @Size(max = 100) @NoHtml String name,
        @NotNull SizeChartGender gender,
        @NotNull GarmentKind kind,
        MeasurementType measurementType,
        Boolean isDefault,
        @NotNull List<SizeChartRowDto> rows) {
}
