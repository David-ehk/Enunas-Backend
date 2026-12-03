package com.enunas.backend.business.entry;

import jakarta.persistence.*;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;
import org.hibernate.annotations.JdbcTypeCode;
import org.hibernate.type.SqlTypes;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.LocalDateTime;

@Entity
@Table(name = "business_entries")
@Getter
@Setter
@NoArgsConstructor
public class BusinessEntry {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false)
    private EntryType type;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false)
    private EntryCategory category;

    @Column(nullable = false)
    private String supplier;

    private String description;
    private String note;

    @Column(nullable = false)
    private LocalDate entryDate;

    /** First day of the counting month. */
    @Column(nullable = false)
    private LocalDate countingMonth;

    @Column(nullable = false)
    private BigDecimal amount;

    private BigDecimal originalAmount;

    @JdbcTypeCode(SqlTypes.CHAR)
    @Column(length = 3)
    private String originalCurrency;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false)
    private VatTreatment vatTreatment;

    @Column(nullable = false)
    private BigDecimal vatRate;

    @Column(nullable = false)
    private BigDecimal vatAmount;

    @Column(nullable = false)
    private BigDecimal countedAmount;

    private String channel;
    private String campaign;
    private String invoiceNumber;
    private String receiptLocation;

    @Column(nullable = false)
    private boolean paidPrivately;

    private Long recurringCostId;

    private LocalDateTime voidedAt;
    private String voidedBy;
    private String voidReason;

    @Column(nullable = false)
    private LocalDateTime createdAt;

    @Column(nullable = false)
    private String createdBy;

    @Column(nullable = false)
    private LocalDateTime updatedAt;
}
