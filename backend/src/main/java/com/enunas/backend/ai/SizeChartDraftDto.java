package com.enunas.backend.ai;

import com.enunas.backend.sizechart.GarmentKind;
import com.enunas.backend.sizechart.MeasurementType;
import com.enunas.backend.sizechart.SizeChartGender;
import com.enunas.backend.sizechart.dto.SizeChartRowDto;

import java.util.List;

/** What the AI read from a size guide. Nothing is saved: the brand reviews it and POSTs it as a chart. */
public record SizeChartDraftDto(String name, SizeChartGender gender, GarmentKind kind, MeasurementType measurementType,
                                List<SizeChartRowDto> rows, List<String> warnings, String confidence) {
}
