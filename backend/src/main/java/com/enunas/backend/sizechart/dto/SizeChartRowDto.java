package com.enunas.backend.sizechart.dto;

import com.enunas.backend.sizechart.SizeChartRow;

import java.math.BigDecimal;

/** One size, all values in cm. {@code position} is output only: the server numbers rows in request order. */
public record SizeChartRowDto(String size, Integer position,
                              BigDecimal chestMin, BigDecimal chestMax,
                              BigDecimal waistMin, BigDecimal waistMax,
                              BigDecimal hipsMin, BigDecimal hipsMax,
                              BigDecimal shoulders, BigDecimal sleeve, BigDecimal inseam) {

    public static SizeChartRowDto from(SizeChartRow r) {
        return new SizeChartRowDto(r.getSize(), r.getPosition(), r.getChestMin(), r.getChestMax(),
                r.getWaistMin(), r.getWaistMax(), r.getHipsMin(), r.getHipsMax(),
                r.getShoulders(), r.getSleeve(), r.getInseam());
    }
}
