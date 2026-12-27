package com.enunas.backend.payment;

import com.enunas.backend.order.OrderStatus;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.annotation.Transactional;

import java.time.LocalDateTime;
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

    @Modifying
    @Transactional
    @Query("update Payment p set p.confirmationMailDue = false where p.order.id = :orderId")
    void confirmationMailSent(@Param("orderId") Long orderId);

    /** Orders paid in that time whose confirmation mail never reached the mail server. */
    @Query("select p.order.id from Payment p where p.confirmationMailDue = true"
            + " and p.order.status in :statuses and p.paidAt between :from and :until order by p.paidAt")
    List<Long> findOrdersMissingTheConfirmationMail(@Param("statuses") Collection<OrderStatus> statuses,
                                                    @Param("from") LocalDateTime from,
                                                    @Param("until") LocalDateTime until);

    /**
     * Batch lookup for a whole page of orders — {@code OrderDtoMapper.loadRelations} uses this to put
     * the provider payment id on each order DTO without going back to the database per order.
     * {@code payments.order_id} is unique, so this is at most one row per order id.
     */
    List<Payment> findByOrderIdIn(Collection<Long> orderIds);
}
