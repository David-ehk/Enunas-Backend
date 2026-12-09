package com.enunas.backend.sizechart;

import jakarta.persistence.*;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;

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
}
