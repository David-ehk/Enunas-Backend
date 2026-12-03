package com.enunas.backend.business.excluded;

import jakarta.persistence.*;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;

import java.time.LocalDateTime;

@Entity
@Table(name = "excluded_orders")
@Getter
@Setter
@NoArgsConstructor
public class ExcludedOrder {

    @Id
    private Long orderId;

    @Column(nullable = false)
    private String reason;

    @Column(nullable = false)
    private String excludedBy;

    @Column(nullable = false)
    private LocalDateTime excludedAt;
}
