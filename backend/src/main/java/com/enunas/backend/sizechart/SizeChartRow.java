package com.enunas.backend.sizechart;

import jakarta.persistence.*;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;

import com.enunas.backend.sizechart.dto.SizeChartRowDto;

import java.math.BigDecimal;

@Entity
@Table(name = "size_chart_rows")
@Getter
@Setter
@NoArgsConstructor
public class SizeChartRow {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @ManyToOne(fetch = FetchType.LAZY, optional = false)
    @JoinColumn(name = "chart_id", nullable = false)
    private SizeChart chart;

    @Column(nullable = false, length = 20)
    private String size;

    @Column(nullable = false)
    private int position;

    private BigDecimal chestMin;
    private BigDecimal chestMax;
    private BigDecimal waistMin;
    private BigDecimal waistMax;
    private BigDecimal hipsMin;
    private BigDecimal hipsMax;
    private BigDecimal shoulders;
    private BigDecimal sleeve;
    private BigDecimal inseam;

    public static SizeChartRow of(SizeChart chart, int position, SizeChartRowDto r) {
        SizeChartRow row = new SizeChartRow();
        row.chart = chart;
        row.size = r.size().trim();
        row.position = position;
        row.chestMin = r.chestMin();
        row.chestMax = r.chestMax();
        row.waistMin = r.waistMin();
        row.waistMax = r.waistMax();
        row.hipsMin = r.hipsMin();
        row.hipsMax = r.hipsMax();
        row.shoulders = r.shoulders();
        row.sleeve = r.sleeve();
        row.inseam = r.inseam();
        return row;
    }
}
