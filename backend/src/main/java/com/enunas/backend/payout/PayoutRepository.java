package com.enunas.backend.payout;

import jakarta.persistence.LockModeType;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import org.springframework.stereotype.Repository;

import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Optional;

@Repository
public interface PayoutRepository extends JpaRepository<Payout, Long> {

    /**
     * For every change of a payout's status: a second call waits here and then sees the status the first one set.
     * Lock order: the payout first, the brand's balance (BrandEconomics) after it.
     */
    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("SELECT p FROM Payout p WHERE p.id = :id")
    Optional<Payout> findByIdForUpdate(@Param("id") Long id);

    boolean existsByBrandPartnerIdAndStatusIn(Long brandPartnerId, List<PayoutStatus> statuses);

    List<Payout> findByBrandPartnerIdOrderByCreatedAtDesc(Long brandPartnerId);

    Page<Payout> findAllByOrderByCreatedAtDesc(Pageable pageable);

    Page<Payout> findByStatusOrderByCreatedAtDesc(PayoutStatus status, Pageable pageable);

    /** What the brand's open payouts together take from its balance: the money to send and the debt they settle. */
    @Query("SELECT COALESCE(SUM(p.amount + p.debtAbsorbed), 0) FROM Payout p WHERE p.brandPartnerId = :brandId " +
           "AND p.status IN (com.enunas.backend.payout.PayoutStatus.PENDING, com.enunas.backend.payout.PayoutStatus.APPROVED)")
    BigDecimal sumOpenForBrand(@Param("brandId") Long brandId);

    Optional<Payout> findByExternalReference(String externalReference);

    @Query("SELECT COUNT(p) FROM Payout p WHERE p.status = :status")
    long countByStatus(@Param("status") PayoutStatus status);

    @Query("SELECT COALESCE(SUM(p.amount), 0) FROM Payout p WHERE p.status = :status")
    BigDecimal sumAmountByStatus(@Param("status") PayoutStatus status);

    @Query("SELECT COALESCE(SUM(p.amount), 0) FROM Payout p " +
           "WHERE p.status = com.enunas.backend.payout.PayoutStatus.PAID " +
           "AND p.paidAt >= :startUtc AND p.paidAt < :endUtc")
    BigDecimal sumPaidAmountInRange(@Param("startUtc") LocalDateTime startUtc,
                                     @Param("endUtc") LocalDateTime endUtc);

    @Query("SELECT COUNT(p) FROM Payout p " +
           "WHERE p.status = com.enunas.backend.payout.PayoutStatus.PAID " +
           "AND p.paidAt >= :startUtc AND p.paidAt < :endUtc")
    long countPaidPayoutsInRange(@Param("startUtc") LocalDateTime startUtc,
                                  @Param("endUtc") LocalDateTime endUtc);
}
