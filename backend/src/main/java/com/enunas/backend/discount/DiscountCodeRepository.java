package com.enunas.backend.discount;

import jakarta.persistence.LockModeType;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import org.springframework.stereotype.Repository;

import java.util.List;
import java.util.Optional;

@Repository
public interface DiscountCodeRepository extends JpaRepository<DiscountCode, Long> {

    Optional<DiscountCode> findByCodeIgnoreCase(String code);

    boolean existsByCodeIgnoreCase(String code);

    /**
     * The code for a change. The row lock keeps a checkout out that reserves a use meanwhile:
     * saving writes all columns and would overwrite its {@code used_count}.
     */
    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("SELECT d FROM DiscountCode d WHERE d.id = :id")
    Optional<DiscountCode> findByIdForUpdate(@Param("id") Long id);

    List<DiscountCode> findByBrand_IdOrderByCreatedAtDesc(Long brandId);

    List<DiscountCode> findAllByOrderByCreatedAtDesc();

    /**
     * Atomic usage reservation — mirrors {@code ProductVariantRepository.decrementStock}.
     * Only succeeds while the code is active, approved and below its usage limit (null = unlimited).
     * Returns 1 on success, 0 if the code is inactive, not approved or exhausted (lost the race).
     */
    @Modifying
    @Query("UPDATE DiscountCode d SET d.usedCount = d.usedCount + 1 " +
           "WHERE d.id = :id AND d.active = true " +
           "AND d.approval = com.enunas.backend.discount.DiscountApproval.APPROVED " +
           "AND (d.maxUses IS NULL OR d.usedCount < d.maxUses)")
    int reserveUsage(@Param("id") Long id);

    /**
     * Mirror of {@link #reserveUsage} for a fully cancelled/refunded order. Conditional decrement
     * so a duplicate call (or a code whose usage was already released) is a no-op rather than
     * going negative — same idempotency shape as the reservation side.
     */
    @Modifying
    @Query("UPDATE DiscountCode d SET d.usedCount = d.usedCount - 1 " +
           "WHERE d.id = :id AND d.usedCount > 0")
    int releaseUsage(@Param("id") Long id);
}
