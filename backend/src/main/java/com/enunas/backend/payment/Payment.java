package com.enunas.backend.payment;

import com.enunas.backend.order.Order;
import jakarta.persistence.*;
import lombok.*;

import java.math.BigDecimal;
import java.time.LocalDateTime;

@Entity
@Table(name = "payments")
@Getter
@Setter
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class Payment {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Version
    private Long version;

    @OneToOne(fetch = FetchType.LAZY)
    @JoinColumn(name = "order_id", nullable = false, unique = true)
    private Order order;

    @Column(nullable = false, precision = 10, scale = 2)
    private BigDecimal amount;

    @Column(nullable = false, length = 3)
    @Builder.Default
    private String currency = "EUR";

    // The button of the checkout (CheckoutPaymentMethod); once paid, Mollie's method id if it names one.
    private String paymentMethod;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false)
    @Builder.Default
    private PaymentStatus status = PaymentStatus.PENDING;

    // Populated by payment gateway webhook (Stripe charge ID, PayPal transaction ID, etc.)
    private String transactionId;

    private LocalDateTime paidAt;

    /**
     * Open claim of the automatic refund of late money (V67), stored together with {@link #paidAt}, which is
     * its age. Null when the refund is recorded or an alert has handed it to the admin.
     */
    @Column(length = 100)
    private String refundClaimKey;

    /** Mollie's last answer: bank transfer chosen, money not here yet. Only meaningful while the order is PENDING. */
    @Column(nullable = false)
    @Builder.Default
    private boolean awaitingBankTransfer = false;

    /** The "we wait for your transfer" mail goes out once, even if the customer switches back and forth. */
    @Column(nullable = false)
    @Builder.Default
    private boolean bankTransferMailSent = false;

    /**
     * The confirmation mail has not reached the mail server yet (V69). Not updatable, so that saving a payment
     * read earlier cannot set it again: only {@link PaymentRepository#confirmationMailSent} clears it.
     */
    @Column(nullable = false, updatable = false)
    @Builder.Default
    private boolean confirmationMailDue = false;

    @Column(updatable = false)
    private LocalDateTime createdAt;

    private LocalDateTime updatedAt;

    @PrePersist
    protected void onCreate() {
        createdAt = LocalDateTime.now();
        updatedAt = LocalDateTime.now();
    }

    @PreUpdate
    protected void onUpdate() {
        updatedAt = LocalDateTime.now();
    }
}
