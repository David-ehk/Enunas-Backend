package com.enunas.backend.payment.alert;

import org.springframework.data.jpa.repository.EntityGraph;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.math.BigDecimal;
import java.util.Collection;
import java.util.List;

public interface PaymentAlertRepository extends JpaRepository<PaymentAlert, Long> {

    /** Refund ids of the order's settled item cancellations, and of the refund of the whole order. */
    @Query(value = "SELECT refund_transaction_id FROM order_items "
            + "WHERE order_id = :orderId AND refund_transaction_id IS NOT NULL "
            + "UNION SELECT refund_transaction_id FROM orders "
            + "WHERE id = :orderId AND refund_transaction_id IS NOT NULL", nativeQuery = true)
    List<String> refundIdsToCheck(@Param("orderId") Long orderId);

    /** False: the refund belongs to cancelled items. */
    @Query(value = "SELECT EXISTS (SELECT 1 FROM orders WHERE id = :orderId AND refund_transaction_id = :refundId)",
            nativeQuery = true)
    boolean isWholeOrderRefund(@Param("orderId") Long orderId, @Param("refundId") String refundId);

    boolean existsByProviderReference(String providerReference);

    boolean existsByOrder_IdAndType(Long orderId, PaymentAlert.Type type);

    @EntityGraph(attributePaths = "order")
    List<PaymentAlert> findByResolvedAtIsNullOrderByDetectedAtDesc();

    long countByResolvedAtIsNull();

    boolean existsByOrder_IdAndResolvedAtIsNullAndTypeIn(Long orderId, Collection<PaymentAlert.Type> types);

    /** Money the customer's bank took back, whether the alert is still open or not. */
    @Query("SELECT COALESCE(SUM(a.amount), 0) FROM PaymentAlert a WHERE a.order.id = :orderId "
            + "AND a.type = com.enunas.backend.payment.alert.PaymentAlert.Type.CHARGEBACK")
    BigDecimal chargedBack(@Param("orderId") Long orderId);

    /**
     * True when the app itself stored this refund id anywhere — i.e. it issued (or reconciled) it — or
     * is sending it right now: its claim is not finished. One statement, so a claim that finishes
     * meanwhile is seen either way.
     */
    @Query(value = """
           SELECT EXISTS (SELECT 1 FROM orders         WHERE refund_transaction_id = :refundId)
               OR EXISTS (SELECT 1 FROM order_items    WHERE refund_transaction_id = :refundId)
               OR EXISTS (SELECT 1 FROM returns        WHERE refund_transaction_id = :refundId)
               OR EXISTS (SELECT 1 FROM ledger_entries WHERE external_reference_id = :refundId)
               OR EXISTS (SELECT 1 FROM orders         WHERE cancel_claim_key = CAST(:claimKey AS varchar))
               OR EXISTS (SELECT 1 FROM returns        WHERE refund_claim_key = CAST(:claimKey AS varchar) AND refund_state IS NULL)
               OR EXISTS (SELECT 1 FROM order_items    WHERE cancellation_claim_key = CAST(:claimKey AS varchar) AND refund_transaction_id IS NULL)
               OR EXISTS (SELECT 1 FROM payments       WHERE refund_claim_key = CAST(:claimKey AS varchar))
           """, nativeQuery = true)
    boolean isRefundKnownToApp(@Param("refundId") String refundId, @Param("claimKey") String claimKey);
}
