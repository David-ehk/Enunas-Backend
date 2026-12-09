package com.enunas.backend.sizechart.dto;

import com.enunas.backend.sizechart.GarmentKind;
import com.enunas.backend.sizechart.MeasurementType;
import com.enunas.backend.sizechart.SizeChart;
import com.enunas.backend.sizechart.SizeChartGender;

import java.util.List;

public record SizeChartResponseDto(Long id, Long brandId, String name, SizeChartGender gender, GarmentKind kind,
                                   MeasurementType measurementType, boolean isDefault, List<SizeChartRowDto> rows) {

    /** Call inside a transaction: the rows are lazy. */
    public static SizeChartResponseDto from(SizeChart c) {
        return new SizeChartResponseDto(c.getId(), c.getBrand().getId(), c.getName(), c.getGender(), c.getKind(),
                c.getMeasurementType(), c.isDefaultChart(), c.getRows().stream().map(SizeChartRowDto::from).toList());
    }
}
