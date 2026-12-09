package com.enunas.backend.sizechart;

import com.enunas.backend.brandpartner.BrandPartner;
import jakarta.persistence.*;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;

import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;

@Entity
@Table(name = "size_charts")
@Getter
@Setter
@NoArgsConstructor
public class SizeChart {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @ManyToOne(fetch = FetchType.LAZY, optional = false)
    @JoinColumn(name = "brand_id", nullable = false)
    private BrandPartner brand;

    @Column(nullable = false, length = 100)
    private String name;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false)
    private SizeChartGender gender;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false)
    private GarmentKind kind;

    @Enumerated(EnumType.STRING)
    @Column(name = "measurement_type", nullable = false)
    private MeasurementType measurementType = MeasurementType.BODY;

    // Not "isDefault": Lombok + Jackson would turn that into a property called "default".
    @Column(name = "is_default", nullable = false)
    private boolean defaultChart;

    @OneToMany(mappedBy = "chart", cascade = CascadeType.ALL, orphanRemoval = true)
    @OrderBy("position")
    private List<SizeChartRow> rows = new ArrayList<>();

    @Column(name = "created_at", nullable = false)
    private LocalDateTime createdAt = LocalDateTime.now();

    @Column(name = "updated_at", nullable = false)
    private LocalDateTime updatedAt = LocalDateTime.now();
}
