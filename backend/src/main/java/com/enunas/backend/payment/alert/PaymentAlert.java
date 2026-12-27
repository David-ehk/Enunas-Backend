package com.enunas.backend.payment.alert;

import com.enunas.backend.order.Order;
import jakarta.persistence.*;
import lombok.*;

import java.math.BigDecimal;
import java.time.LocalDateTime;

/** Money that left through the provider without the app doing it. An admin has to act on it. */
@Entity
@Table(name = "payment_alerts")
@Getter
@Setter
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class PaymentAlert {

    public enum Type { CHARGEBACK, EXTERNAL_REFUND, ITEM_REFUND_FAILED, ORDER_REFUND_FAILED, REFUND_UNCLEAR }

    /** Outcome of booking a chargeback against the brand; null on alerts that are not booked. */
    public enum BookingStatus { BOOKED, SKIPPED_PRIOR_REFUNDS, FAILED }

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @ManyToOne(fetch = FetchType.LAZY, optional = false)
    @JoinColumn(name = "order_id", nullable = false)
    private Order order;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false, length = 20)
    private Type type;

    @Column(name = "provider_reference", nullable = false, unique = true, length = 100)
    private String providerReference;

    @Column(nullable = false, precision = 10, scale = 2)
    private BigDecimal amount;

    @Column(name = "detected_at", nullable = false)
    private LocalDateTime detectedAt;

    @Column(name = "resolved_at")
    private LocalDateTime resolvedAt;

    @Column(name = "resolved_by_admin_email")
    private String resolvedByAdminEmail;

    @Column(name = "resolution_note", length = 500)
    private String resolutionNote;

    @Enumerated(EnumType.STRING)
    @Column(name = "booking_status", length = 30)
    private BookingStatus bookingStatus;

    /** Detail for a FAILED booking, or the text of a REFUND_UNCLEAR. */
    @Column(name = "booking_note", length = 500)
    private String bookingNote;
}
