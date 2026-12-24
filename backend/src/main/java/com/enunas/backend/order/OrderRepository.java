package com.enunas.backend.order;

import com.enunas.backend.customer.dto.CustomerOrderStatsDto;
import com.enunas.backend.customer.dto.CustomerOrderStatsRow;
import com.enunas.backend.user.User;
import jakarta.persistence.LockModeType;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import org.springframework.stereotype.Repository;

import java.time.LocalDateTime;
import java.util.Collection;
import java.util.List;
import java.util.Optional;

@Repository
public interface OrderRepository extends JpaRepository<Order, Long> {

    /**
     * JPQL condition on {@code o}: the order was really confirmed as paid once, whatever happened to it
     * later. The one rule for everything a brand may see. PENDING was never paid and every status after
     * it can only be reached through PAID, except CANCELLED: there the ORDER_PAYMENT booking decides. It
     * is written in the same transaction as PAID and is append-only. {@code paidAt} would not do: it is
     * also set when money arrives for an order that is over or sold out.
     */
    String CONFIRMED_PAID = """
            (o.status NOT IN (com.enunas.backend.order.OrderStatus.PENDING,
                              com.enunas.backend.order.OrderStatus.CANCELLED)
             OR (o.status = com.enunas.backend.order.OrderStatus.CANCELLED
                 AND EXISTS (SELECT 1 FROM LedgerEntry l WHERE l.orderId = o.id
                     AND l.entryType = com.enunas.backend.ledger.LedgerEntryType.ORDER_PAYMENT)))
            """;

    Page<Order> findByBuyerOrderByCreatedAtDesc(User buyer, Pageable pageable);

    /**
     * Pessimistic row lock used by the payment webhook to serialize the PENDING→PAID transition.
     * Concurrent duplicate webhooks block here until the winner commits, then see status = PAID and
     * no-op — preventing a double booking / double payout.
     */
    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("SELECT o FROM Order o WHERE o.id = :id")
    Optional<Order> findByIdForUpdate(@Param("id") Long id);

    Optional<Order> findByOrderNumber(String orderNumber);

    Page<Order> findAllByOrderByCreatedAtDesc(Pageable pageable);

    Page<Order> findByStatus(OrderStatus status, Pageable pageable);

    /** Only orders the brand may see, see {@link #CONFIRMED_PAID}. */
    @Query("SELECT DISTINCT o FROM Order o " +
            "JOIN o.items i " +
            "JOIN i.variant v " +
            "JOIN v.product p " +
            "WHERE p.creator.id = :creatorId AND " + CONFIRMED_PAID)
    Page<Order> findByBrandPartnerCreatorId(@Param("creatorId") Long creatorId, Pageable pageable);

    @Query("SELECT COUNT(o) > 0 FROM Order o WHERE o.id = :id AND " + CONFIRMED_PAID)
    boolean wasConfirmedPaid(@Param("id") Long id);

    /** How often a code was used by paid orders and not given back by a cancellation or refund. */
    @Query("SELECT COUNT(o) FROM Order o WHERE o.discountCode = :code AND o.discountUsageReleased = false AND "
            + CONFIRMED_PAID)
    int countPaidDiscountUses(@Param("code") String code);

    /** Left join: an order without a payment row must still expire. */
    @Query("SELECT new com.enunas.backend.order.UnpaidOrder(o.id, o.orderNumber, p.transactionId, p.amount)"
            + " FROM Order o LEFT JOIN Payment p ON p.order = o"
            + " WHERE o.status = :status AND o.createdAt < :cutoff ORDER BY o.id")
    List<UnpaidOrder> findUnpaidCreatedBefore(@Param("status") OrderStatus status, @Param("cutoff") LocalDateTime cutoff);

    @Query("SELECT new com.enunas.backend.order.UnpaidOrder(o.id, o.orderNumber, p.transactionId, p.amount)"
            + " FROM Payment p JOIN p.order o WHERE o.status = :status AND o.id = :id")
    Optional<UnpaidOrder> findUnpaid(@Param("status") OrderStatus status, @Param("id") Long id);

    boolean existsByStatusAndCreatedAtBefore(OrderStatus status, LocalDateTime cutoff);

    List<Order> findByBuyer_IdAndStatusInOrderByCreatedAtAscIdAsc(Long buyerId, Collection<OrderStatus> statuses);

    /** Whether the buyer has any OTHER completed sale — false means {@code orderId} is their first. */
    @Query("SELECT COUNT(o) > 0 FROM Order o WHERE o.buyer.id = :buyerId AND o.id <> :orderId"
            + " AND o.status IN :statuses")
    boolean hasOtherPaidOrder(@Param("buyerId") Long buyerId, @Param("orderId") Long orderId,
                              @Param("statuses") Collection<OrderStatus> statuses);

    /**
     * True while this buyer has an order neither side is finished with — the gate on erasing their
     * account (DSGVO Art. 17(3)(e): processing still needed to exercise or defend legal claims).
     *
     * <p>Settled means CANCELLED, REFUNDED, or DELIVERED with the 14-day Widerruf window closed.
     * Everything else counts as in flight, which is deliberately wider than "unpaid or unshipped":
     * a RETURN_REQUESTED order needs the customer's identity to refund against, and a DELIVERED
     * one still inside its return window can become that at any moment. A null deliveredAt is
     * treated as still open rather than assumed old.
     */
    @Query("""
            SELECT COUNT(o) > 0 FROM Order o
            WHERE o.buyer = :buyer
              AND o.status <> com.enunas.backend.order.OrderStatus.CANCELLED
              AND o.status <> com.enunas.backend.order.OrderStatus.REFUNDED
              AND NOT (o.status = com.enunas.backend.order.OrderStatus.DELIVERED
                       AND o.deliveredAt IS NOT NULL
                       AND o.deliveredAt <= :returnWindowClosedBefore)
            """)
    boolean hasUnsettledOrders(@Param("buyer") User buyer,
                               @Param("returnWindowClosedBefore") LocalDateTime returnWindowClosedBefore);

    /**
     * Powers the customer-facing BESTELLUNGEN/AUSGEGEBEN tiles (GET /customer/me) — computed on
     * read, not a denormalized counter (see Customer entity / CustomerOrderStatsDto javadoc for
     * why). PENDING (never paid) and CANCELLED (only reachable from PENDING) are the only
     * exclusions: everything else — including REFUNDED — reflects an order that was actually
     * placed and paid for, same convention as {@code OrderItemRepository.findVat22fLineItems}.
     * COUNT/SUM without GROUP BY always returns exactly one row, so this never returns null even
     * for a buyer with zero qualifying orders.
     */
    @Query("""
            SELECT new com.enunas.backend.customer.dto.CustomerOrderStatsDto(
                COUNT(o), COALESCE(SUM(o.total), 0))
            FROM Order o
            WHERE o.buyer = :buyer
              AND o.status IN :statuses
            """)
    CustomerOrderStatsDto getOrderStatsByBuyer(@Param("buyer") User buyer,
                                               @Param("statuses") Collection<OrderStatus> statuses);

    /**
     * Batch form of {@link #getOrderStatsByBuyer} for the admin customer list, which needs the
     * same two figures for a whole page at once. GROUP BY drops buyers with no qualifying orders
     * entirely, so callers must default a missing row to zero rather than expecting one row per
     * customer.
     */
    @Query("""
            SELECT new com.enunas.backend.customer.dto.CustomerOrderStatsRow(
                o.buyer.id, COUNT(o), COALESCE(SUM(o.total), 0))
            FROM Order o
            WHERE o.buyer.id IN :buyerIds
              AND o.status IN :statuses
            GROUP BY o.buyer.id
            """)
    List<CustomerOrderStatsRow> getOrderStatsByBuyerIds(@Param("buyerIds") Collection<Long> buyerIds,
                                                        @Param("statuses") Collection<OrderStatus> statuses);
}
