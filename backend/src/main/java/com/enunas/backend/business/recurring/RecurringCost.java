package com.enunas.backend.business.recurring;

import com.enunas.backend.business.entry.EntryCategory;
import com.enunas.backend.business.entry.VatTreatment;
import jakarta.persistence.*;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.LocalDateTime;

@Entity
@Table(name = "recurring_costs")
@Getter
@Setter
@NoArgsConstructor
public class RecurringCost {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Column(nullable = false)
    private String supplier;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false)
    private EntryCategory category;

    @Column(nullable = false)
    private BigDecimal expectedAmount;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false)
    private VatTreatment vatTreatment;

    @Column(nullable = false)
    private BigDecimal vatRate;

    private String channel;
    private String campaign;
    private String description;

    /** First day of the month. */
    @Column(nullable = false)
    private LocalDate firstMonth;

    private LocalDate lastMonth;

    @Column(nullable = false)
    private boolean active = true;

    @Column(nullable = false)
    private LocalDateTime createdAt;

    @Column(nullable = false)
    private String createdBy;
}
