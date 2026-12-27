package com.enunas.backend.payment;

import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.annotation.Transactional;

import java.util.Collection;
import java.util.List;
import java.util.Optional;

@Repository
public interface PaymentRepository extends JpaRepository<Payment, Long> {

    Optional<Payment> findByOrderId(Long orderId);

    Optional<Payment> findByTransactionId(String transactionId);

    Optional<Payment> findByOrderOrderNumber(String orderNumber);

    /**
     * Sets the provider payment id only if none is stored: checkout and webhook may race, and the id
     * is never overwritten. Raises the version, so a stale entity cannot write the null back.
     *
     * @return 0 when the row already had an id
     */
    @Modifying
    @Transactional
    @Query("update versioned Payment p set p.transactionId = :transactionId, p.updatedAt = local datetime where p.id = :id and p.transactionId is null")
    int attachTransactionId(@Param("id") Long id, @Param("transactionId") String transactionId);

    /**
     * Batch lookup for a whole page of orders — {@code OrderDtoMapper.loadRelations} uses this to put
     * the provider payment id on each order DTO without going back to the database per order.
     * {@code payments.order_id} is unique, so this is at most one row per order id.
     */
    List<Payment> findByOrderIdIn(Collection<Long> orderIds);
}
