package com.enunas.backend.upsell;

import jakarta.persistence.*;
import lombok.*;

import com.enunas.backend.common.MoneyMath;

import java.math.BigDecimal;
import java.time.LocalDateTime;

/** The result of the one roll a paid order gets. Ineligible rolls are kept so the order never re-rolls. */
@Entity
@Table(name = "upsell_offer")
@Getter
@Setter
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class UpsellOffer {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Column(nullable = false, unique = true)
    private Long orderId;

    @Column(nullable = false)
    private Long customerId;

    /** Snapshot reference (no foreign key): the product may since have been deleted. */
    private Long productId;

    private Long listingId;

    /** Whole percent (10 = 10 %), snapshot of {@code app.upsell.percent} at creation. */
    @Column(nullable = false)
    private short percent;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false)
    private UpsellStatus status;

    @Column(nullable = false)
    private LocalDateTime createdAt;

    private LocalDateTime expiresAt;

    private Long redeemedOrderId;

    /** The single lifecycle rule: an OFFERED offer past its deadline reads as EXPIRED. */
    public UpsellStatus statusAt(LocalDateTime now) {
        return status == UpsellStatus.OFFERED && now.isAfter(expiresAt) ? UpsellStatus.EXPIRED : status;
    }

    /** Whether the roll produced an offer at all (it may since have expired or been redeemed). */
    public boolean isEligible() {
        return status != UpsellStatus.NOT_ELIGIBLE;
    }

    /** The discount on ONE unit at {@code unitGross}, rounded to cents HALF_UP. */
    public BigDecimal unitDiscount(BigDecimal unitGross) {
        return MoneyMath.round2(unitGross.multiply(BigDecimal.valueOf(percent)).movePointLeft(2));
    }
}
